package com.nuvio.tv.ui.screens.calendar

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import com.nuvio.tv.ui.pointer.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.LightweightCard
import com.nuvio.tv.ui.screens.home.NextUpInfo
import com.nuvio.tv.ui.theme.NuvioMotion
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.util.isRtlLayout
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sign

private val PanelWidth = 312.dp
private val CellGap = 6.dp
private val ArtworkWidth = 16.dp
private val ArtworkHeight = 24.dp
private val ArtworkStep = 11.dp
private val MonthSlideDistance = 32.dp
private const val CELL_FOCUS_SCALE = 1.06f
private const val MONTH_SLIDE_MS = 220

@Composable
internal fun CalendarMonthView(
    state: CalendarUiState,
    autoFocus: Boolean,
    onAutoFocused: () -> Unit,
    onEpisodeClick: (NextUpInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = remember { Locale.getDefault() }
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val todayMonth = YearMonth.from(state.today)
    var monthValue by rememberSaveable { mutableStateOf(todayMonth.toString()) }
    val month = remember(monthValue) { YearMonth.parse(monthValue) }
    var selectedEpochDay by rememberSaveable { mutableLongStateOf(state.today.toEpochDay()) }
    val selectedDate = remember(selectedEpochDay) { LocalDate.ofEpochDay(selectedEpochDay) }
    var lastEpisodeKey by rememberSaveable { mutableStateOf<String?>(null) }
    val restoreKey = remember { lastEpisodeKey }
    var restorePending by remember { mutableStateOf(restoreKey != null) }
    var pendingFocusDate by remember { mutableStateOf<LocalDate?>(null) }
    val cells = remember(month, firstDayOfWeek, state.today, state.daysByDate) {
        buildMonthGrid(month, firstDayOfWeek, state.today, state.daysByDate)
    }
    val cellRequesters = remember(month, firstDayOfWeek) { cells.associate { it.date to FocusRequester() } }
    val panelRequester = remember { FocusRequester() }
    val focusMemory = remember { FocusMemory() }
    val currentSelectedDate by rememberUpdatedState(selectedDate)

    fun focusCell(date: LocalDate) {
        cellRequesters[date]?.let { requester -> runCatching { requester.requestFocus() } }
    }

    fun showMonth(target: YearMonth, focusDate: LocalDate?) {
        monthValue = target.toString()
        selectedEpochDay = (focusDate ?: if (target == todayMonth) state.today else target.atDay(1)).toEpochDay()
        pendingFocusDate = focusDate
    }

    val nextDate = remember(selectedDate, state.daysByDate) {
        state.daysByDate.keys.firstOrNull { it.isAfter(selectedDate) }
    }

    LaunchedEffect(autoFocus) {
        if (!autoFocus || restorePending) return@LaunchedEffect
        withFrameNanos { }
        focusCell(currentSelectedDate)
        onAutoFocused()
    }

    LaunchedEffect(pendingFocusDate, cellRequesters) {
        val target = pendingFocusDate ?: return@LaunchedEffect
        withFrameNanos { }
        focusCell(target)
        pendingFocusDate = null
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .dpadRepeatThrottle()
            .restoreFocus(focusMemory) { cellRequesters[currentSelectedDate] }
            .padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.xl),
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xl)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            MonthNavigation(
                month = month,
                locale = locale,
                canGoBack = month > state.firstMonth,
                canGoForward = month < state.lastMonth,
                onPrevious = { showMonth(month.minusMonths(1), null) },
                onNext = { showMonth(month.plusMonths(1), null) },
                onToday = { showMonth(todayMonth, state.today) },
                onFocusTarget = { focusMemory.target = it }
            )
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
            WeekdayHeader(firstDayOfWeek = firstDayOfWeek, locale = locale)
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
            MonthGrid(
                month = month,
                cells = cells,
                requesters = cellRequesters,
                isSelected = { date -> date == currentSelectedDate },
                onCellFocused = { date ->
                    selectedEpochDay = date.toEpochDay()
                    focusMemory.target = cellRequesters[date]
                },
                onCellClick = { cell ->
                    // Pointer clicks do not focus the cell, so select it here as well;
                    // D-pad selection still happens on focus.
                    selectedEpochDay = cell.date.toEpochDay()
                    focusMemory.target = cellRequesters[cell.date]
                    runCatching { panelRequester.requestFocus() }
                },
                modifier = Modifier.weight(1f)
            )
        }
        CalendarDayPanel(
            date = selectedDate,
            today = state.today,
            day = state.daysByDate[selectedDate],
            nextDate = nextDate,
            isLoading = !state.isLoaded || (state.isRefreshing && state.daysByDate.isEmpty()),
            blurUnwatchedEpisodes = state.blurUnwatchedEpisodes,
            watchedKeys = state.watchedKeys,
            useEpisodeThumbnails = state.useEpisodeThumbnails,
            firstItemRequester = panelRequester,
            restoreKey = restoreKey.takeIf { restorePending },
            onRestoreHandled = { restored ->
                restorePending = false
                if (!restored) focusCell(selectedDate)
            },
            onExitToGrid = { focusCell(selectedDate) },
            onJumpTo = { date ->
                if (date in cellRequesters) {
                    selectedEpochDay = date.toEpochDay()
                    focusCell(date)
                } else {
                    showMonth(YearMonth.from(date), date)
                }
            },
            onEpisodeClick = { info, key ->
                lastEpisodeKey = key
                onEpisodeClick(info)
            },
            onFocusTarget = { focusMemory.target = it },
            modifier = Modifier
                .width(PanelWidth)
                .fillMaxHeight()
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MonthNavigation(
    month: YearMonth,
    locale: Locale,
    canGoBack: Boolean,
    canGoForward: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    onFocusTarget: (FocusRequester) -> Unit
) {
    val title = remember(month, locale) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMMy"), locale).format(month)
    }
    val previousRequester = remember { FocusRequester() }
    val nextRequester = remember { FocusRequester() }
    val todayRequester = remember { FocusRequester() }
    val iconColors = IconButtonDefaults.colors(
        containerColor = NuvioTheme.colors.BackgroundCard,
        contentColor = NuvioTheme.colors.TextPrimary
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onPrevious,
            enabled = canGoBack,
            colors = iconColors,
            modifier = Modifier
                .size(36.dp)
                .reportFocus(previousRequester, onFocusTarget)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.calendar_previous_month)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = NuvioTheme.colors.TextPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .padding(horizontal = NuvioTheme.spacing.sm)
                .widthIn(min = 180.dp)
        )
        IconButton(
            onClick = onNext,
            enabled = canGoForward,
            colors = iconColors,
            modifier = Modifier
                .size(36.dp)
                .reportFocus(nextRequester, onFocusTarget)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.calendar_next_month)
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        Button(
            onClick = onToday,
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            ),
            modifier = Modifier.reportFocus(todayRequester, onFocusTarget)
        ) {
            Text(text = stringResource(R.string.calendar_today), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun WeekdayHeader(firstDayOfWeek: DayOfWeek, locale: Locale) {
    val labels = remember(firstDayOfWeek, locale) {
        (0 until 7).map { offset ->
            firstDayOfWeek.plus(offset.toLong()).getDisplayName(TextStyle.SHORT, locale).uppercase(locale)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CellGap)
    ) {
        labels.forEach { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = NuvioTheme.colors.TextTertiary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = NuvioTheme.spacing.xs)
            )
        }
    }
}

@Composable
private fun MonthGrid(
    month: YearMonth,
    cells: List<CalendarMonthCell>,
    requesters: Map<LocalDate, FocusRequester>,
    isSelected: (LocalDate) -> Boolean,
    onCellFocused: (LocalDate) -> Unit,
    onCellClick: (CalendarMonthCell) -> Unit,
    modifier: Modifier = Modifier
) {
    val slideDistancePx = with(LocalDensity.current) { MonthSlideDistance.toPx() }
    val slide = remember { Animatable(0f) }
    val slideSign = if (isRtlLayout()) -1f else 1f
    var shownMonth by remember { mutableStateOf(month) }
    LaunchedEffect(month) {
        val direction = month.compareTo(shownMonth).sign
        shownMonth = month
        if (direction == 0) return@LaunchedEffect
        slide.snapTo(direction.toFloat())
        slide.animateTo(0f, tween(MONTH_SLIDE_MS, easing = NuvioTheme.motion.easings.emphasized))
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = slide.value * slideDistancePx * slideSign
                alpha = 1f - abs(slide.value) * 0.6f
            },
        verticalArrangement = Arrangement.spacedBy(CellGap)
    ) {
        cells.chunked(7).forEachIndexed { weekIndex, week ->
            key(weekIndex) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(CellGap)
                ) {
                    week.forEach { cell ->
                        key(cell.date.toEpochDay()) {
                            MonthCell(
                                cell = cell,
                                isSelected = isSelected,
                                focusRequester = requesters.getValue(cell.date),
                                onFocused = onCellFocused,
                                onClick = onCellClick
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun RowScope.MonthCell(
    cell: CalendarMonthCell,
    isSelected: (LocalDate) -> Boolean,
    focusRequester: FocusRequester,
    onFocused: (LocalDate) -> Unit,
    onClick: (CalendarMonthCell) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) CELL_FOCUS_SCALE else 1f,
        animationSpec = NuvioMotion.focusTween(),
        label = "calendarCellScale"
    )
    val shape = remember { RoundedCornerShape(10.dp) }
    val selectedColor = NuvioTheme.focusRing.solidColor
    val containerColor = when {
        focused -> NuvioTheme.colors.FocusBackground
        !cell.inMonth -> Color.Transparent
        cell.day != null -> NuvioTheme.colors.BackgroundCard
        else -> NuvioTheme.colors.BackgroundCard.copy(alpha = 0.45f)
    }
    LightweightCard(
        onClick = { onClick(cell) },
        shape = shape,
        containerColor = containerColor,
        focusedBorder = Border(border = NuvioTheme.focusRing.border(2.dp), shape = shape),
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .drawWithContent {
                drawContent()
                if (!focused && isSelected(cell.date)) {
                    val stroke = 1.5.dp.toPx()
                    drawRoundRect(
                        color = selectedColor.copy(alpha = 0.7f),
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(10.dp.toPx()),
                        style = Stroke(stroke)
                    )
                }
            }
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused(cell.date)
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(NuvioTheme.spacing.xs)
                .graphicsLayer { alpha = if (cell.inMonth) 1f else 0.4f }
        ) {
            DayNumber(cell = cell)
            if (cell.artwork.isNotEmpty()) {
                ArtworkStack(
                    artwork = cell.artwork,
                    overflow = cell.overflow,
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DayNumber(cell: CalendarMonthCell) {
    val text = cell.date.dayOfMonth.toString()
    if (cell.isToday) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(NuvioTheme.focusRing.solidColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = NuvioTheme.colors.Background
            )
        }
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (cell.day != null) FontWeight.Bold else FontWeight.Medium,
            color = if (cell.day != null) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary,
            modifier = Modifier.padding(start = NuvioTheme.spacing.xxs)
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ArtworkStack(
    artwork: List<String?>,
    overflow: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = with(density) { ArtworkWidth.roundToPx() }
    val heightPx = with(density) { ArtworkHeight.roundToPx() }
    val artworkShape = remember { RoundedCornerShape(3.dp) }
    val outline = NuvioTheme.colors.Background
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom) {
        Box(modifier = Modifier.width(ArtworkWidth + ArtworkStep * (artwork.size - 1)).height(ArtworkHeight)) {
            artwork.forEachIndexed { index, url ->
                val request = remember(url, widthPx, heightPx) {
                    url?.let {
                        ImageRequest.Builder(context)
                            .data(it)
                            .size(width = widthPx, height = heightPx)
                            .crossfade(true)
                            .build()
                    }
                }
                Box(
                    modifier = Modifier
                        .offset(x = ArtworkStep * index)
                        .size(width = ArtworkWidth, height = ArtworkHeight)
                        .clip(artworkShape)
                        .background(NuvioTheme.colors.SurfaceVariant)
                        .border(1.dp, outline, artworkShape)
                ) {
                    if (request != null) {
                        AsyncImage(
                            model = request,
                            contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
        if (overflow > 0) {
            Text(
                text = "+$overflow",
                style = MaterialTheme.typography.labelSmall,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.padding(start = NuvioTheme.spacing.xxs)
            )
        }
    }
}
