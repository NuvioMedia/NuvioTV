package com.nuvio.tv.ui.screens.calendar

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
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
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

private const val REFRESH_DEBOUNCE_MS = 400L
private const val STATE_SHARE_TIMEOUT_MS = 5_000L

@Immutable
data class CalendarUiState(
    val days: List<CalendarDay> = emptyList(),
    val focusDayIndex: Int = 0,
    val focusReady: Boolean = false,
    val isLoaded: Boolean = false,
    val isRefreshing: Boolean = false,
    val blurUnwatchedEpisodes: Boolean = false
)

@OptIn(FlowPreview::class)
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val calendarRepository: CalendarRepository,
    layoutPreferenceDataStore: LayoutPreferenceDataStore
) : ViewModel() {
    private val refreshBaseline = calendarRepository.completedRefreshes.value
    private var startedWithCache: Boolean? = null

    val uiState: StateFlow<CalendarUiState> = combine(
        calendarRepository.series,
        calendarRepository.isRefreshing,
        calendarRepository.completedRefreshes,
        layoutPreferenceDataStore.blurUnwatchedEpisodes
    ) { series, refreshing, completed, blur ->
        val zone = ZoneId.systemDefault()
        val nowMs = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val days = buildCalendarDays(series, nowMs, zone, today, ::formatEpisodeAirDateLabel)
        val cached = startedWithCache ?: days.isNotEmpty().also { startedWithCache = it }
        val refreshed = completed > refreshBaseline
        CalendarUiState(
            days = days,
            focusDayIndex = calendarFocusDayIndex(days, today),
            focusReady = days.isNotEmpty() && (cached || refreshed),
            isLoaded = days.isNotEmpty() || refreshed,
            isRefreshing = refreshing,
            blurUnwatchedEpisodes = blur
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
}
