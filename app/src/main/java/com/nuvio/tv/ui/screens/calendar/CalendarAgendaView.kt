package com.nuvio.tv.ui.screens.calendar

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.ContinueWatchingCard
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.home.NextUpInfo
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private val DateColumnWidth = 64.dp
private const val PAST_DAY_ALPHA = 0.55f

@Composable
internal fun CalendarAgendaView(
    state: CalendarUiState,
    autoFocus: Boolean,
    onAutoFocused: () -> Unit,
    onEpisodeClick: (NextUpInfo) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val restoreRequester = remember { FocusRequester() }
    val focusMemory = remember { FocusMemory() }
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val restoreKey = remember { focusedKey }
    var restorePending by remember { mutableStateOf(restoreKey != null) }
    var contentHasFocus by remember { mutableStateOf(false) }

    LaunchedEffect(autoFocus, state.focusReady, state.focusDayIndex) {
        if (restoreKey != null || contentHasFocus || !state.focusReady) return@LaunchedEffect
        listState.scrollToItem(state.focusDayIndex)
        if (!autoFocus) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
        onAutoFocused()
    }

    LaunchedEffect(restorePending, state.days) {
        if (!restorePending || state.days.isEmpty()) return@LaunchedEffect
        val dayIndex = state.days.indexOfFirst { day -> day.items.any { it.calendarKey == restoreKey } }
        if (dayIndex >= 0) {
            listState.scrollToItem(dayIndex)
            withFrameNanos { }
            runCatching { restoreRequester.requestFocus() }
        }
        restorePending = false
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .pointerVerticalDragScroll(listState)
            .dpadRepeatThrottle()
            .restoreFocus(focusMemory) { focusRequester }
            .onFocusChanged { if (it.hasFocus) contentHasFocus = true },
        contentPadding = PaddingValues(top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xl)
    ) {
        when {
            state.days.isNotEmpty() -> itemsIndexed(
                items = state.days,
                key = { _, day -> day.date.toEpochDay() },
                contentType = { _, _ -> "day" }
            ) { index, day ->
                AgendaDayRow(
                    day = day,
                    today = state.today,
                    blurUnwatchedEpisodes = state.blurUnwatchedEpisodes,
                    watchedKeys = state.watchedKeys,
                    useEpisodeThumbnails = state.useEpisodeThumbnails,
                    firstItemFocusRequester = focusRequester.takeIf { index == state.focusDayIndex },
                    restoreKey = restoreKey.takeIf { restorePending },
                    restoreRequester = restoreRequester,
                    onItemFocused = { key, requester ->
                        focusedKey = key
                        focusMemory.target = requester
                    },
                    onEpisodeClick = onEpisodeClick
                )
            }
            !state.isLoaded || state.isRefreshing -> item(key = "loading", contentType = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(400.dp),
                    contentAlignment = Alignment.Center
                ) {
                    LoadingIndicator()
                }
            }
            else -> item(key = "empty", contentType = "empty") {
                EmptyScreenState(
                    title = stringResource(R.string.calendar_empty_title),
                    subtitle = stringResource(R.string.calendar_empty_subtitle),
                    icon = Icons.Default.CalendarMonth
                )
            }
        }
    }
}

@Composable
private fun AgendaDayRow(
    day: CalendarDay,
    today: LocalDate,
    blurUnwatchedEpisodes: Boolean,
    watchedKeys: Set<String>,
    useEpisodeThumbnails: Boolean,
    firstItemFocusRequester: FocusRequester?,
    restoreKey: String?,
    restoreRequester: FocusRequester,
    onItemFocused: (String, FocusRequester) -> Unit,
    onEpisodeClick: (NextUpInfo) -> Unit
) {
    val rowState = rememberLazyListState(
        initialFirstVisibleItemIndex = day.items.indexOfFirst { it.calendarKey == restoreKey }.coerceAtLeast(0)
    )
    val rowMemory = remember { FocusMemory() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        DateBadge(
            date = day.date,
            today = today,
            modifier = Modifier
                .padding(start = NuvioTheme.spacing.xxxl)
                .width(DateColumnWidth)
        )
        LazyRow(
            state = rowState,
            modifier = Modifier
                .weight(1f)
                .restoreFocus(rowMemory),
            contentPadding = PaddingValues(start = NuvioTheme.spacing.md, end = NuvioTheme.spacing.xxxl),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = day.items,
                key = { _, item -> item.calendarKey },
                contentType = { _, _ -> "episode" }
            ) { index, item ->
                var focused by remember { mutableStateOf(false) }
                val ownRequester = remember { FocusRequester() }
                val key = item.calendarKey
                ContinueWatchingCard(
                    item = item,
                    onClick = { onEpisodeClick(item.info) },
                    onLongPress = {},
                    useEpisodeThumbnails = useEpisodeThumbnails,
                    blurUnwatchedEpisodes = blurUnwatchedEpisodes && key !in watchedKeys,
                    isFocused = focused,
                    showAiredBadge = false,
                    modifier = Modifier
                        .then(
                            if (index == 0 && firstItemFocusRequester != null) {
                                Modifier.focusRequester(firstItemFocusRequester)
                            } else {
                                Modifier
                            }
                        )
                        .then(if (key == restoreKey) Modifier.focusRequester(restoreRequester) else Modifier)
                        .focusRequester(ownRequester)
                        .onFocusChanged { state ->
                            focused = state.isFocused
                            if (state.isFocused) {
                                rowMemory.target = ownRequester
                                onItemFocused(key, ownRequester)
                            }
                        }
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DateBadge(date: LocalDate, today: LocalDate, modifier: Modifier = Modifier) {
    val locale = remember { Locale.getDefault() }
    val isToday = date == today
    val accent = NuvioTheme.focusRing.solidColor
    val weekday = if (isToday) {
        stringResource(R.string.calendar_today).uppercase(locale)
    } else {
        remember(date, locale) { date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).uppercase(locale) }
    }
    val month = remember(date, locale) { date.month.getDisplayName(TextStyle.SHORT, locale).uppercase(locale) }
    Column(
        modifier = modifier.graphicsLayer { alpha = if (date.isBefore(today)) PAST_DAY_ALPHA else 1f },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = weekday,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.2.sp,
            color = if (isToday) accent else NuvioTheme.colors.TextTertiary,
            maxLines = 1
        )
        Text(
            text = date.dayOfMonth.toString(),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = if (isToday) accent else NuvioTheme.colors.TextPrimary,
            maxLines = 1
        )
        Text(
            text = month,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.2.sp,
            color = NuvioTheme.colors.TextTertiary,
            maxLines = 1
        )
    }
}
