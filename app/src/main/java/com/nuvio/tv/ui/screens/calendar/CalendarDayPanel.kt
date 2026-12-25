package com.nuvio.tv.ui.screens.calendar

import android.text.format.DateFormat
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import com.nuvio.tv.R
import com.nuvio.tv.ui.util.RtlKeyUtils
import com.nuvio.tv.ui.util.isRtlLayout
import com.nuvio.tv.ui.components.CwNewSeasonBadgeColor
import com.nuvio.tv.ui.components.CwPremiereBadgeColor
import com.nuvio.tv.ui.components.LightweightCard
import com.nuvio.tv.ui.components.continueWatchingImageModel
import com.nuvio.tv.ui.components.continueWatchingShouldBlur
import com.nuvio.tv.ui.util.BlurTransformation
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.home.NextUpInfo
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.computeAirDateBadgeTextShort
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.toAbsoluteAlignment

private val ThumbnailWidth = 104.dp
private const val THUMBNAIL_ASPECT = 16f / 9f

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun CalendarDayPanel(
    date: LocalDate,
    today: LocalDate,
    day: CalendarDay?,
    nextDate: LocalDate?,
    isLoading: Boolean,
    blurUnwatchedEpisodes: Boolean,
    watchedKeys: Set<String>,
    useEpisodeThumbnails: Boolean,
    firstItemRequester: FocusRequester,
    restoreKey: String?,
    onRestoreHandled: (Boolean) -> Unit,
    onExitToGrid: () -> Unit,
    onJumpTo: (LocalDate) -> Unit,
    onEpisodeClick: (NextUpInfo, String) -> Unit,
    onFocusTarget: (FocusRequester) -> Unit,
    modifier: Modifier = Modifier
) {
    val items = day?.items.orEmpty()
    val restoreRequester = remember { FocusRequester() }
    // The grid sits before the panel, so it is on the panel's left in LTR and its right in RTL.
    val exitKeyCode = RtlKeyUtils.startDpadKey(isRtlLayout())
    val restoreIndex = items.indexOfFirst { it.calendarKey == restoreKey }
    LaunchedEffect(restoreKey, items) {
        if (restoreKey == null) return@LaunchedEffect
        if (restoreIndex < 0 && isLoading) return@LaunchedEffect
        withFrameNanos { }
        val restored = restoreIndex >= 0 && runCatching { restoreRequester.requestFocus() }.isSuccess
        onRestoreHandled(restored)
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(NuvioTheme.radii.xl))
            .background(NuvioTheme.colors.BackgroundCard.copy(alpha = 0.6f))
            .padding(NuvioTheme.spacing.md)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.keyCode != exitKeyCode) return@onPreviewKeyEvent false
                if (native.action == AndroidKeyEvent.ACTION_UP) onExitToGrid()
                true
            }
    ) {
        Text(
            text = remember(date) { formatPanelDate(date) },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = NuvioTheme.colors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = panelSubtitle(date, today, items, isLoading),
            style = MaterialTheme.typography.labelMedium,
            color = if (date == today) NuvioTheme.focusRing.solidColor else NuvioTheme.colors.TextTertiary,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
        when {
            items.isNotEmpty() -> LazyColumn(
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                contentPadding = PaddingValues(vertical = NuvioTheme.spacing.xxs),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(items, key = { _, item -> item.calendarKey }) { index, item ->
                    val requester = when (index) {
                        restoreIndex -> restoreRequester
                        0 -> firstItemRequester
                        else -> null
                    }
                    CalendarEpisodeRow(
                        item = item,
                        blurUnwatched = blurUnwatchedEpisodes && item.calendarKey !in watchedKeys,
                        useEpisodeThumbnails = useEpisodeThumbnails,
                        focusRequester = requester,
                        extraFocusRequester = firstItemRequester.takeIf { index == 0 && requester !== firstItemRequester },
                        onClick = { onEpisodeClick(item.info, item.calendarKey) },
                        onFocusTarget = onFocusTarget
                    )
                }
            }
            isLoading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
            }
            else -> Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.EventBusy,
                    contentDescription = null,
                    tint = NuvioTheme.colors.TextTertiary,
                    modifier = Modifier.size(36.dp)
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.calendar_day_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextSecondary
                )
                if (nextDate != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))
                    Button(
                        onClick = { onJumpTo(nextDate) },
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.SurfaceVariant,
                            contentColor = NuvioTheme.colors.TextPrimary
                        ),
                        modifier = Modifier.reportFocus(firstItemRequester, onFocusTarget)
                    ) {
                        Text(
                            text = stringResource(R.string.calendar_next_airing, remember(nextDate) { formatShortDate(nextDate) }),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CalendarEpisodeRow(
    item: ContinueWatchingItem.NextUp,
    blurUnwatched: Boolean,
    useEpisodeThumbnails: Boolean,
    focusRequester: FocusRequester?,
    extraFocusRequester: FocusRequester?,
    onClick: () -> Unit,
    onFocusTarget: (FocusRequester) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val ownRequester = remember { FocusRequester() }
    val shape = remember { RoundedCornerShape(NuvioTheme.radii.md) }
    val context = LocalContext.current
    val density = LocalDensity.current
    val info = item.info
    val image = continueWatchingImageModel(item, useEpisodeThumbnails)
    val blurThumbnail = continueWatchingShouldBlur(item, blurUnwatched, useEpisodeThumbnails)
    val request = remember(image, blurThumbnail) {
        image?.let {
            val widthPx = with(density) { ThumbnailWidth.roundToPx() }
            ImageRequest.Builder(context)
                .data(it)
                .size(width = widthPx, height = (widthPx / THUMBNAIL_ASPECT).toInt())
                .crossfade(true)
                .apply { if (blurThumbnail) transformations(BlurTransformation()) }
                .build()
        }
    }
    LightweightCard(
        onClick = onClick,
        shape = shape,
        containerColor = if (focused) NuvioTheme.colors.FocusBackground else Color.Transparent,
        focusedBorder = Border(border = NuvioTheme.focusRing.border(2.dp), shape = shape),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(if (extraFocusRequester != null) Modifier.focusRequester(extraFocusRequester) else Modifier)
            .focusRequester(ownRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocusTarget(ownRequester)
            }
    ) {
        Row(
            modifier = Modifier.padding(NuvioTheme.spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            Box(
                modifier = Modifier
                    .width(ThumbnailWidth)
                    .aspectRatio(THUMBNAIL_ASPECT)
                    .clip(RoundedCornerShape(NuvioTheme.radii.sm))
                    .background(NuvioTheme.colors.SurfaceVariant)
            ) {
                if (request != null) {
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = info.name,
                    modifier = Modifier.align(info.name.contentTextDirection().toAbsoluteAlignment()),
                    style = MaterialTheme.typography.titleSmall.copy(textDirection = info.name.contentTextDirection()),
                    fontWeight = FontWeight.SemiBold,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val episodeTitleDirection = (info.episodeTitle?.takeIf { it.isNotBlank() } ?: info.name).contentTextDirection()
                Text(
                    text = episodeLine(info),
                    modifier = Modifier.align(episodeTitleDirection.toAbsoluteAlignment()),
                    style = MaterialTheme.typography.labelMedium.copy(textDirection = episodeTitleDirection),
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                StatusChip(info = info)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StatusChip(info: NextUpInfo) {
    val context = LocalContext.current
    val (text, background, color) = when {
        info.isPremiere -> Triple(stringResource(R.string.calendar_premiere), CwPremiereBadgeColor, Color.White)
        info.isNewSeasonRelease -> Triple(
            if (info.hasAired) {
                stringResource(R.string.cw_new_season)
            } else {
                computeAirDateBadgeTextShort(context, info.released, info.airDateLabel) ?: stringResource(R.string.calendar_upcoming)
            },
            CwNewSeasonBadgeColor,
            Color.White
        )
        !info.hasAired -> Triple(
            computeAirDateBadgeTextShort(context, info.released, info.airDateLabel) ?: stringResource(R.string.calendar_upcoming),
            NuvioTheme.colors.SurfaceVariant,
            NuvioTheme.colors.TextPrimary
        )
        else -> Triple(
            stringResource(if (info.isDigitalRelease) R.string.calendar_released else R.string.calendar_aired),
            Color.Transparent,
            NuvioTheme.colors.TextTertiary
        )
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = color,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(NuvioTheme.radii.xs))
            .background(background)
            .padding(
                horizontal = if (background == Color.Transparent) NuvioTheme.spacing.none else NuvioTheme.spacing.sm,
                vertical = NuvioTheme.spacing.xxs
            )
    )
}

@Composable
private fun episodeLine(info: NextUpInfo): String {
    if (info.isDigitalRelease) return stringResource(R.string.calendar_digital_release)
    val code = stringResource(R.string.season_episode_format, info.season, info.episode)
    val title = info.episodeTitle?.takeIf { it.isNotBlank() }
    return if (title == null) code else "$code · $title"
}

@Composable
private fun panelSubtitle(
    date: LocalDate,
    today: LocalDate,
    items: List<ContinueWatchingItem.NextUp>,
    isLoading: Boolean
): String {
    val movies = items.count { it.info.isDigitalRelease }
    val episodes = items.size - movies
    val countText = when {
        items.isNotEmpty() -> listOfNotNull(
            if (episodes > 0) pluralStringResource(R.plurals.calendar_episode_count, episodes, episodes) else null,
            if (movies > 0) pluralStringResource(R.plurals.calendar_movie_count, movies, movies) else null
        ).joinToString(" · ")
        isLoading -> stringResource(R.string.calendar_updating)
        else -> stringResource(R.string.calendar_day_empty)
    }
    return when (date) {
        today -> "${stringResource(R.string.calendar_today)} · $countText"
        today.plusDays(1) -> "${stringResource(R.string.calendar_tomorrow)} · $countText"
        today.minusDays(1) -> "${stringResource(R.string.calendar_yesterday)} · $countText"
        else -> countText
    }
}

private fun formatShortDate(date: LocalDate): String {
    val locale = Locale.getDefault()
    val skeleton = if (date.year == LocalDate.now().year) "EEEdMMM" else "EEEdMMMy"
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
}

private fun formatPanelDate(date: LocalDate): String {
    val locale = Locale.getDefault()
    val skeleton = if (date.year == LocalDate.now().year) "EEEEdMMMM" else "EEEEdMMMMy"
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
}
