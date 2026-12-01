package com.nuvio.tv.ui.screens.calendar

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.domain.model.CalendarViewMode
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.continueWatchingUsesEpisodeThumbnails
import com.nuvio.tv.ui.util.formatEpisodeAirDateLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject

private const val REFRESH_DEBOUNCE_MS = 400L
private const val STATE_SHARE_TIMEOUT_MS = 5_000L

@Immutable
data class CalendarUiState(
    val days: List<CalendarDay> = emptyList(),
    val daysByDate: Map<LocalDate, CalendarDay> = emptyMap(),
    val today: LocalDate = LocalDate.now(),
    val firstMonth: YearMonth = YearMonth.now(),
    val lastMonth: YearMonth = YearMonth.now(),
    val focusDayIndex: Int = 0,
    val focusReady: Boolean = false,
    val isLoaded: Boolean = false,
    val isRefreshing: Boolean = false,
    val blurUnwatchedEpisodes: Boolean = false,
    val useEpisodeThumbnails: Boolean = true,
    val watchedKeys: Set<String> = emptySet()
)

private data class CalendarArtwork(
    val blurUnwatchedEpisodes: Boolean,
    val useEpisodeThumbnails: Boolean
)

@OptIn(FlowPreview::class)
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val calendarRepository: CalendarRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val watchProgressRepository: WatchProgressRepository
) : ViewModel() {
    private val refreshBaseline = calendarRepository.completedRefreshes.value
    private var startedWithCache: Boolean? = null

    val viewMode: StateFlow<CalendarViewMode?> = layoutPreferenceDataStore.calendarViewMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val artwork = combine(
        layoutPreferenceDataStore.blurUnwatchedEpisodes,
        layoutPreferenceDataStore.useEpisodeThumbnailsInCw,
        layoutPreferenceDataStore.continueWatchingCardStyle
    ) { blur, useEpisodeThumbnails, cardStyle ->
        CalendarArtwork(blur, continueWatchingUsesEpisodeThumbnails(cardStyle, useEpisodeThumbnails))
    }

    val uiState: StateFlow<CalendarUiState> = combine(
        calendarRepository.series,
        calendarRepository.isRefreshing,
        calendarRepository.completedRefreshes,
        artwork,
        watchProgressRepository.allProgress
    ) { series, refreshing, completed, artwork, _ ->
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val firstMonth = YearMonth.from(today).minusMonths(1)
        val horizon = today.plusDays(CALENDAR_FUTURE_DAYS)
        val allDays = buildCalendarDays(series, nowMs, zone, firstMonth.atDay(1), horizon, ::formatEpisodeAirDateLabel)
        val agendaStart = today.minusDays(CALENDAR_PAST_DAYS)
        val days = allDays.filter { !it.date.isBefore(agendaStart) }
        val lastDataMonth = allDays.lastOrNull()?.let { YearMonth.from(it.date) }
        val lastMonth = listOfNotNull(YearMonth.from(today).plusMonths(1), lastDataMonth).max()
        val cached = startedWithCache ?: days.isNotEmpty().also { startedWithCache = it }
        val refreshed = completed > refreshBaseline
        CalendarUiState(
            days = days,
            daysByDate = allDays.associateBy { it.date },
            today = today,
            firstMonth = firstMonth,
            lastMonth = lastMonth,
            focusDayIndex = calendarFocusDayIndex(days, today),
            focusReady = days.isNotEmpty() && (cached || refreshed),
            isLoaded = allDays.isNotEmpty() || refreshed,
            isRefreshing = refreshing,
            blurUnwatchedEpisodes = artwork.blurUnwatchedEpisodes,
            useEpisodeThumbnails = artwork.useEpisodeThumbnails,
            watchedKeys = if (artwork.blurUnwatchedEpisodes) {
                calendarWatchedKeys(
                    allDays,
                    watchProgressRepository.getWatchedShowEpisodes(),
                    watchProgressRepository.getShowIdSiblings()
                )
            } else {
                emptySet()
            }
        )
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STATE_SHARE_TIMEOUT_MS), CalendarUiState())

    init {
        calendarRepository.targets
            .map { targets -> targets.map { it.contentId } }
            .distinctUntilChanged()
            .debounce(REFRESH_DEBOUNCE_MS)
            .onEach { calendarRepository.refresh() }
            .launchIn(viewModelScope)
    }

    fun setViewMode(mode: CalendarViewMode) {
        viewModelScope.launch { layoutPreferenceDataStore.setCalendarViewMode(mode) }
    }
}
