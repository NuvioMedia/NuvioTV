package com.nuvio.tv.ui.screens.calendar

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.ContinueWatchingCard
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.home.ContinueWatchingItem
import com.nuvio.tv.ui.screens.home.NextUpInfo
import com.nuvio.tv.ui.theme.NuvioTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CalendarScreen(
    viewModel: CalendarViewModel = hiltViewModel(),
    showBuiltInHeader: Boolean = true,
    onEpisodeClick: (NextUpInfo) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val restoreRequester = remember { FocusRequester() }
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val restoreKey = remember { focusedKey }
    var restorePending by remember { mutableStateOf(restoreKey != null) }
    var contentHasFocus by remember { mutableStateOf(false) }
    val today = remember { LocalDate.now() }

    LaunchedEffect(uiState.focusReady, uiState.focusDayIndex) {
        if (focusedKey != null || contentHasFocus || !uiState.focusReady) return@LaunchedEffect
        listState.scrollToItem(uiState.focusDayIndex + 1)
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(restorePending, uiState.days) {
        if (!restorePending || uiState.days.isEmpty()) return@LaunchedEffect
        val dayIndex = uiState.days.indexOfFirst { day -> day.items.any { it.calendarKey == restoreKey } }
        if (dayIndex >= 0) {
            listState.scrollToItem(dayIndex + 1)
            withFrameNanos { }
            runCatching { restoreRequester.requestFocus() }
        }
        restorePending = false
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { if (it.hasFocus) contentHasFocus = true },
        contentPadding = PaddingValues(top = NuvioTheme.spacing.xl, bottom = NuvioTheme.spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xl)
    ) {
        item(key = "header", contentType = "header") {
            CalendarHeader(
                showBuiltInHeader = showBuiltInHeader,
                showUpdating = uiState.isRefreshing && uiState.days.isNotEmpty()
            )
        }
        when {
            uiState.days.isNotEmpty() -> itemsIndexed(
                items = uiState.days,
                key = { _, day -> day.date.toEpochDay() },
                contentType = { _, _ -> "day" }
            ) { index, day ->
                CalendarDayRow(
                    day = day,
                    today = today,
                    blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
                    firstItemFocusRequester = focusRequester.takeIf { index == uiState.focusDayIndex },
                    restoreKey = restoreKey.takeIf { restorePending },
                    restoreRequester = restoreRequester,
                    onItemFocused = { focusedKey = it },
                    onEpisodeClick = onEpisodeClick
                )
            }
            !uiState.isLoaded || uiState.isRefreshing -> item(key = "loading", contentType = "loading") {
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

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CalendarHeader(showBuiltInHeader: Boolean, showUpdating: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTheme.spacing.xxxl),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.calendar_title),
            style = MaterialTheme.typography.headlineMedium,
            color = if (showBuiltInHeader) NuvioTheme.colors.TextPrimary else Color.Transparent,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp
        )
        if (showUpdating) {
            Text(
                text = stringResource(R.string.calendar_updating),
                style = MaterialTheme.typography.labelLarge,
                color = NuvioTheme.colors.TextTertiary
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun CalendarDayRow(
    day: CalendarDay,
    today: LocalDate,
    blurUnwatchedEpisodes: Boolean,
    firstItemFocusRequester: FocusRequester?,
    restoreKey: String?,
    restoreRequester: FocusRequester,
    onItemFocused: (String) -> Unit,
    onEpisodeClick: (NextUpInfo) -> Unit
) {
    val rowState = rememberLazyListState(
        initialFirstVisibleItemIndex = day.items.indexOfFirst { it.calendarKey == restoreKey }.coerceAtLeast(0)
    )
    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
        Text(
            text = calendarDayLabel(day.date, today),
            style = MaterialTheme.typography.titleLarge,
            color = if (day.date == today) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl)
        )
        LazyRow(
            state = rowState,
            modifier = Modifier.focusRestorer(),
            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xxxl),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = day.items,
                key = { _, item -> item.calendarKey },
                contentType = { _, _ -> "episode" }
            ) { index, item ->
                var focused by remember { mutableStateOf(false) }
                val key = item.calendarKey
                ContinueWatchingCard(
                    item = item,
                    onClick = { onEpisodeClick(item.info) },
                    onLongPress = {},
                    blurUnwatchedEpisodes = blurUnwatchedEpisodes,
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
                        .onFocusChanged { state ->
                            focused = state.isFocused
                            if (state.isFocused) onItemFocused(key)
                        }
                )
            }
        }
    }
}

private val ContinueWatchingItem.NextUp.calendarKey: String
    get() = "${info.contentId}|${info.videoId}"

@Composable
private fun calendarDayLabel(date: LocalDate, today: LocalDate): String =
    when (ChronoUnit.DAYS.between(today, date)) {
        0L -> stringResource(R.string.calendar_today)
        1L -> stringResource(R.string.calendar_tomorrow)
        -1L -> stringResource(R.string.calendar_yesterday)
        else -> remember(date, today) {
            val locale = Locale.getDefault()
            val skeleton = if (date.year == today.year) "EEEEdMMMM" else "EEEEdMMMMy"
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
        }
    }
