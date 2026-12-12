package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.core.calendar.PREMIERE_LEAD_MS
import com.nuvio.tv.core.calendar.PREMIERE_WINDOW_MS
import com.nuvio.tv.core.calendar.premiereEpisode
import com.nuvio.tv.core.calendar.videoSeriesId
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.data.local.CachedPremiereEnrichment
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.ui.util.formatEpisodeAirDateLabel
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

private const val PREMIERE_REFRESH_DELAY_MS = 5_000L
private const val PREMIERE_REFRESH_TTL_MS = 15 * 60_000L
private const val PREMIERE_ENRICHMENT_TTL_MS = 24 * 60 * 60_000L
private val PREMIERE_NAME_SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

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

private fun ContinueWatchingItem.NextUp.premiereEnrichmentKey(): String = "${info.contentId}|${info.videoId}"

internal fun ContinueWatchingItem.NextUp.withPremiereEnrichment(enriched: CachedPremiereEnrichment?): ContinueWatchingItem.NextUp {
    if (enriched == null) return this
    return copy(
        info = info.copy(
            logo = info.logo ?: enriched.logo,
            episodeTitle = info.episodeTitle ?: enriched.episodeTitle,
            episodeDescription = enriched.episodeDescription ?: info.episodeDescription,
            thumbnail = info.thumbnail ?: enriched.thumbnail,
            imdbRating = enriched.imdbRating ?: info.imdbRating,
            genres = enriched.genres.ifEmpty { info.genres },
            releaseInfo = enriched.releaseInfo ?: info.releaseInfo,
            contentLanguage = enriched.contentLanguage ?: info.contentLanguage
        )
    )
}

private suspend fun HomeViewModel.loadLibraryPremiereEnrichment(profileId: Int) {
    if (libraryPremiereEnrichmentLoaded) return
    val stored = cwEnrichmentCache.getPremiereEnrichments(profileId)
    // A profile switch during the read cleared the map for the new profile; it loads its own.
    if (profileManager.activeProfileId.value != profileId) return
    stored.forEach { entry -> libraryPremiereEnrichment.putIfAbsent(entry.key, entry) }
    libraryPremiereEnrichmentLoaded = true
}

/**
 * [cards] were built for [profileId], which the caller captured before it first suspended. The save
 * below names it and runs only while it is still active, so a switch cannot store them for another.
 */
private suspend fun HomeViewModel.enrichLibraryPremieres(
    cards: List<ContinueWatchingItem.NextUp>,
    profileId: Int
): Boolean {
    val staleBefore = System.currentTimeMillis() - PREMIERE_ENRICHMENT_TTL_MS
    val stale = cards.filter { card ->
        val key = card.premiereEnrichmentKey()
        key !in libraryPremiereRefreshedKeys ||
            (libraryPremiereEnrichment[key]?.storedAtMs ?: 0L) < staleBefore
    }
    if (stale.isEmpty()) return false
    if (!libraryPremiereEnrichmentStarted) {
        initialCwResolved.first { it }
        delay(PREMIERE_REFRESH_DELAY_MS)
        libraryPremiereEnrichmentStarted = true
    }
    var enrichedAny = false
    stale.forEach { card ->
        val enriched = try {
            enrichPremiereNextUpItem(card) { meta ->
                meta.videos.firstOrNull { it.id == card.info.videoId }
                    ?: meta.videos.firstOrNull { it.season == 1 && it.episode == 1 }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return@forEach
        }
        libraryPremiereRefreshedKeys += card.premiereEnrichmentKey()
        if (enriched === card) return@forEach
        val info = enriched.info
        libraryPremiereEnrichment[card.premiereEnrichmentKey()] = CachedPremiereEnrichment(
            key = card.premiereEnrichmentKey(),
            logo = info.logo,
            episodeTitle = info.episodeTitle,
            episodeDescription = info.episodeDescription,
            thumbnail = info.thumbnail,
            imdbRating = info.imdbRating,
            genres = info.genres,
            releaseInfo = info.releaseInfo,
            contentLanguage = info.contentLanguage,
            storedAtMs = System.currentTimeMillis()
        )
        enrichedAny = true
    }
    if (enrichedAny && profileManager.activeProfileId.value == profileId) {
        val keys = cards.mapTo(HashSet()) { it.premiereEnrichmentKey() }
        cwEnrichmentCache.savePremiereEnrichments(
            libraryPremiereEnrichment.values.filter { it.key in keys },
            profileId = profileId
        )
    }
    return enrichedAny
}

internal class LibraryPremiereOverlay {
    private var shownMain: List<ContinueWatchingItem>? = null
    private var shownUpcoming: List<ContinueWatchingItem>? = null
    private var premieres: List<ContinueWatchingItem.NextUp>? = null
    private var sortMode: ContinueWatchingSortMode? = null
    private var enabled = false
    private var merged: HomeUiState? = null

    fun apply(
        state: HomeUiState,
        premieres: List<ContinueWatchingItem.NextUp>,
        sortMode: ContinueWatchingSortMode
    ): HomeUiState {
        val unchanged = state.continueWatchingItems === shownMain &&
            state.upcomingItems === shownUpcoming &&
            premieres === this.premieres &&
            sortMode == this.sortMode &&
            state.continueWatchingEnabled == enabled
        if (!unchanged) {
            shownMain = state.continueWatchingItems
            shownUpcoming = state.upcomingItems
            this.premieres = premieres
            this.sortMode = sortMode
            enabled = state.continueWatchingEnabled
            merged = applyLibraryPremieres(state, premieres, sortMode).takeIf { it !== state }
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
    sortMode: ContinueWatchingSortMode
): HomeUiState {
    if (premieres.isEmpty() || !state.continueWatchingEnabled) return state
    val shown = state.continueWatchingItems + state.upcomingItems
    val shownIds = shown.flatMapTo(HashSet()) { it.premiereMatchIds() }
    val shownByName by lazy(LazyThreadSafetyMode.NONE) { shown.groupBy { normalizePremiereName(it.displayName()) } }
    val added = premieres.filterNot { premiere ->
        val id = premiere.info.contentId
        if (id in shownIds) return@filterNot true
        val name = normalizePremiereName(premiere.info.name)
        val namespace = idNamespace(id)
        name.isNotEmpty() && shownByName[name].orEmpty().any { item ->
            namespace == null || item.premiereMatchIds().none { it != id && idNamespace(it) == namespace }
        }
    }
    if (added.isEmpty()) return state
    val (main, upcoming) = splitUpcomingItems(sortContinueWatchingItems(shown + added, sortMode), sortMode)
    return state.copy(continueWatchingItems = main, upcomingItems = upcoming)
}

private fun ContinueWatchingItem.premiereMatchIds(): Set<String> {
    val videoId = when (this) {
        is ContinueWatchingItem.InProgress -> progress.videoId
        is ContinueWatchingItem.NextUp -> info.videoId
    }
    return setOfNotNull(contentId(), videoSeriesId(videoId))
}

private fun ContinueWatchingItem.displayName(): String = when (this) {
    is ContinueWatchingItem.InProgress -> progress.name
    is ContinueWatchingItem.NextUp -> info.name
}

private fun idNamespace(id: String): String? = when {
    id.startsWith("tt") -> "imdb"
    ':' in id -> id.substringBefore(':').lowercase(Locale.ROOT)
    else -> null
}

internal fun normalizePremiereName(name: String?): String {
    val lowered = Normalizer.normalize(name.orEmpty(), Normalizer.Form.NFC).lowercase(Locale.ROOT)
    return lowered.split(PREMIERE_NAME_SEPARATORS).filter { it.isNotEmpty() }.joinToString(" ")
}

private data class PremiereCardInputs(
    val series: List<CalendarSeries>,
    val dismissed: Set<String>,
    val showUnaired: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.libraryPremiereCardsFlow(): Flow<List<ContinueWatchingItem.NextUp>> =
    layoutPreferenceDataStore.showPremieresInCw
        .distinctUntilChanged()
        .flatMapLatest { enabled ->
            if (!enabled) {
                flowOf(emptyList())
            } else {
                combine(
                    calendarRepository.premieres,
                    traktSettingsDataStore.dismissedNextUpKeys,
                    layoutPreferenceDataStore.showUnairedNextUp,
                    libraryPremiereRecompute
                ) { series, dismissed, showUnaired, _ ->
                    PremiereCardInputs(series, dismissed, showUnaired)
                }.transformLatest { (series, dismissed, showUnaired) ->
                    // Captured before the first suspension: the cards below belong to this profile.
                    val profileId = profileManager.activeProfileId.value
                    loadLibraryPremiereEnrichment(profileId)
                    fun cards() = libraryPremiereCards(
                        series, System.currentTimeMillis(), dismissed, showUnaired, ::formatEpisodeAirDateLabel
                    ).map { card -> card.withPremiereEnrichment(libraryPremiereEnrichment[card.premiereEnrichmentKey()]) }
                    val shown = cards()
                    emit(shown)
                    if (enrichLibraryPremieres(shown, profileId)) emit(cards())
                    while (true) {
                        val nowMs = System.currentTimeMillis()
                        val nextMs = nextLibraryPremiereChangeMs(series, nowMs) ?: break
                        val waitMs = nextMs - nowMs + CW_RELEASE_REFRESH_MARGIN_MS
                        if (waitMs > CW_RELEASE_REFRESH_MAX_WAIT_MS) {
                            delay(CW_RELEASE_REFRESH_MAX_WAIT_MS)
                            continue
                        }
                        delay(waitMs)
                        val due = cards()
                        emit(due)
                        if (enrichLibraryPremieres(due, profileId)) emit(cards())
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .onStart { emit(emptyList()) }
        .distinctUntilChanged()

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
