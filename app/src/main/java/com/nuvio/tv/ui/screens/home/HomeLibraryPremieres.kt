package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.core.calendar.PREMIERE_LEAD_MS
import com.nuvio.tv.core.calendar.PREMIERE_WINDOW_MS
import com.nuvio.tv.core.calendar.hasConflictingNamespaceId
import com.nuvio.tv.core.calendar.isEpisodic
import com.nuvio.tv.core.calendar.normalizePremiereTitle
import com.nuvio.tv.core.calendar.premiereEpisode
import com.nuvio.tv.core.calendar.validSiblingIds
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.ui.util.formatEpisodeAirDateLabel
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val PREMIERE_REFRESH_DELAY_MS = 5_000L
private const val PREMIERE_REFRESH_TTL_MS = 15 * 60_000L

internal fun libraryPremiereCards(
    series: List<CalendarSeries>,
    nowMs: Long,
    dismissedNextUpKeys: Set<String>,
    showUnairedNextUp: Boolean,
    formatAirDate: (LocalDate) -> String
): List<ContinueWatchingItem.NextUp> = series.mapNotNull { entry ->
    val premiere = entry.premiereEpisode() ?: return@mapNotNull null
    val releasedAt = parseEpisodeReleaseInstant(premiere.released)?.toEpochMilli() ?: return@mapNotNull null
    val hasAired = releasedAt <= nowMs
    val inWindow = if (hasAired) {
        nowMs - releasedAt <= PREMIERE_WINDOW_MS
    } else {
        showUnairedNextUp && releasedAt - nowMs <= PREMIERE_LEAD_MS
    }
    if (!inWindow) return@mapNotNull null
    if (nextUpDismissKey(entry.contentId, 1, 0) in dismissedNextUpKeys) return@mapNotNull null
    ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = entry.contentId,
            contentType = entry.contentType,
            name = entry.name,
            poster = entry.poster,
            backdrop = entry.background,
            logo = entry.logo,
            videoId = premiere.videoId,
            season = 1,
            episode = 1,
            episodeTitle = premiere.title,
            thumbnail = premiere.thumbnail,
            released = premiere.released,
            hasAired = hasAired,
            airDateLabel = if (hasAired) null else parseEpisodeReleaseLocalDate(premiere.released)?.let(formatAirDate),
            lastWatched = 0L,
            sortTimestamp = if (hasAired) releasedAt else 0L,
            releaseTimestamp = releasedAt,
            isReleaseAlert = hasAired,
            isPremiere = true,
            seedSeason = 1,
            seedEpisode = 0
        )
    )
}

internal class LibraryPremiereOverlay {
    private var shownMain: List<ContinueWatchingItem>? = null
    private var shownUpcoming: List<ContinueWatchingItem>? = null
    private var premieres: List<ContinueWatchingItem.NextUp>? = null
    private var sortMode: ContinueWatchingSortMode? = null
    private var siblings: Map<String, Set<String>>? = null
    private var enabled = false
    private var merged: HomeUiState? = null

    fun apply(
        state: HomeUiState,
        premieres: List<ContinueWatchingItem.NextUp>,
        sortMode: ContinueWatchingSortMode,
        siblings: Map<String, Set<String>> = emptyMap()
    ): HomeUiState {
        val unchanged = state.continueWatchingItems === shownMain &&
            state.upcomingItems === shownUpcoming &&
            premieres === this.premieres &&
            sortMode == this.sortMode &&
            siblings == this.siblings &&
            state.continueWatchingEnabled == enabled
        if (!unchanged) {
            shownMain = state.continueWatchingItems
            shownUpcoming = state.upcomingItems
            this.premieres = premieres
            this.sortMode = sortMode
            this.siblings = siblings
            enabled = state.continueWatchingEnabled
            merged = applyLibraryPremieres(state, premieres, sortMode, siblings).takeIf { it !== state }
        }
        val rows = merged ?: return state
        return state.copy(continueWatchingItems = rows.continueWatchingItems, upcomingItems = rows.upcomingItems)
    }
}

internal fun nextLibraryPremiereChangeMs(series: List<CalendarSeries>, nowMs: Long): Long? =
    series.asSequence()
        .mapNotNull { entry -> entry.premiereEpisode()?.released?.let(::parseEpisodeReleaseInstant)?.toEpochMilli() }
        .flatMap { releasedAt -> sequenceOf(releasedAt - PREMIERE_LEAD_MS, releasedAt, releasedAt + PREMIERE_WINDOW_MS) }
        .filter { it > nowMs }
        .minOrNull()

internal fun applyLibraryPremieres(
    state: HomeUiState,
    premieres: List<ContinueWatchingItem.NextUp>,
    sortMode: ContinueWatchingSortMode,
    siblings: Map<String, Set<String>> = emptyMap()
): HomeUiState {
    if (premieres.isEmpty() || !state.continueWatchingEnabled) return state
    val shown = state.continueWatchingItems + state.upcomingItems
    val shownIds = HashSet<String>()
    val shownIdsByTitle = HashMap<String, MutableList<Set<String>>>()
    for (item in shown) {
        val isEpisodicItem = when (item) {
            is ContinueWatchingItem.NextUp -> true
            is ContinueWatchingItem.InProgress -> item.progress.contentType.isEpisodic()
        }
        if (!isEpisodicItem) continue
        val ids = validSiblingIds(item.contentId(), siblings)
        shownIds += ids
        val rawName = when (item) {
            is ContinueWatchingItem.InProgress -> item.progress.name
            is ContinueWatchingItem.NextUp -> item.info.name
        }
        val normalizedTitle = normalizePremiereTitle(rawName)
        if (normalizedTitle.isNotEmpty()) {
            shownIdsByTitle.getOrPut(normalizedTitle) { ArrayList() }.add(ids)
        }
    }
    val added = ArrayList<ContinueWatchingItem.NextUp>()
    for (card in premieres) {
        val ids = validSiblingIds(card.info.contentId, siblings)
        if (ids.any { it in shownIds }) continue
        val normalizedTitle = normalizePremiereTitle(card.info.name)
        val matchesByTitle = normalizedTitle.isNotEmpty() &&
            shownIdsByTitle[normalizedTitle].orEmpty().any { existingIds ->
                !hasConflictingNamespaceId(ids, existingIds)
            }
        if (matchesByTitle) continue
        shownIds += ids
        if (normalizedTitle.isNotEmpty()) {
            shownIdsByTitle.getOrPut(normalizedTitle) { ArrayList() }.add(ids)
        }
        added += card
    }
    if (added.isEmpty()) return state
    val (main, upcoming) = splitUpcomingItems(sortContinueWatchingItems(shown + added, sortMode), sortMode)
    return state.copy(continueWatchingItems = main, upcomingItems = upcoming)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.libraryPremiereCardsFlow(): Flow<List<ContinueWatchingItem.NextUp>> = combine(
    calendarRepository.premieres,
    traktSettingsDataStore.dismissedNextUpKeys,
    layoutPreferenceDataStore.showUnairedNextUp,
    libraryPremiereRecompute
) { series, dismissed, showUnaired, _ ->
    Triple(series, dismissed, showUnaired)
}.transformLatest { (series, dismissed, showUnaired) ->
    fun cards() = libraryPremiereCards(
        series, System.currentTimeMillis(), dismissed, showUnaired, ::formatEpisodeAirDateLabel
    )
    emit(cards())
    while (true) {
        val nowMs = System.currentTimeMillis()
        val nextMs = nextLibraryPremiereChangeMs(series, nowMs) ?: break
        val waitMs = nextMs - nowMs + CW_RELEASE_REFRESH_MARGIN_MS
        if (waitMs > CW_RELEASE_REFRESH_MAX_WAIT_MS) {
            delay(CW_RELEASE_REFRESH_MAX_WAIT_MS)
            continue
        }
        delay(waitMs)
        emit(cards())
    }
}.distinctUntilChanged().flowOn(Dispatchers.Default)

internal fun HomeViewModel.observeLibraryPremiereRefresh() {
    viewModelScope.launch {
        initialCwResolved.first { it }
        delay(PREMIERE_REFRESH_DELAY_MS)
        calendarRepository.premiereRefreshIds.collect { ids ->
            lastLibraryPremiereRefreshAtMs = SystemClock.elapsedRealtime()
            calendarRepository.refresh(ids)
        }
    }
}

internal fun HomeViewModel.refreshLibraryPremieresIfStale() {
    libraryPremiereRecompute.value++
    val nowMs = SystemClock.elapsedRealtime()
    if (lastLibraryPremiereRefreshAtMs == 0L || nowMs - lastLibraryPremiereRefreshAtMs < PREMIERE_REFRESH_TTL_MS) return
    lastLibraryPremiereRefreshAtMs = nowMs
    viewModelScope.launch { calendarRepository.refresh(calendarRepository.premiereRefreshIds.first()) }
}
