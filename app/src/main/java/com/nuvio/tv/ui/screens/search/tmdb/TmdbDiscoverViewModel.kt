package com.nuvio.tv.ui.screens.search.tmdb

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.tmdb.TmdbDiscoverBrowser
import com.nuvio.tv.data.local.TmdbDiscoverSavedState
import com.nuvio.tv.data.local.TmdbDiscoverStateDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TmdbDiscoverDefaults
import com.nuvio.tv.domain.model.TmdbDiscoverEntity
import com.nuvio.tv.domain.model.TmdbDiscoverFilters
import com.nuvio.tv.domain.model.TmdbDiscoverSort
import com.nuvio.tv.domain.model.TmdbDiscoverTab
import com.nuvio.tv.domain.model.isTv
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class TmdbEntityKind {
    COMPANY,
    PERSON,
    KEYWORD
}

@Immutable
data class TmdbDiscoverUiState(
    val tab: TmdbDiscoverTab = TmdbDiscoverTab.MOVIES,
    val filtersByTab: Map<TmdbDiscoverTab, TmdbDiscoverFilters> = defaultFiltersByTab(),
    val genres: List<Pair<Int, String>> = emptyList(),
    val results: List<MetaPreview> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = false,
    val totalResults: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val initialized: Boolean = false,
    val entitySearchQuery: String = "",
    val entitySearchResults: List<TmdbDiscoverEntity> = emptyList(),
    val entitySearchLoading: Boolean = false,
    val trendingPeople: List<TmdbDiscoverEntity> = emptyList()
) {
    val filters: TmdbDiscoverFilters get() = filtersByTab[tab] ?: TmdbDiscoverFilters()
    val isTv: Boolean get() = tab.isTv(filters)
}

private fun defaultFiltersByTab(): Map<TmdbDiscoverTab, TmdbDiscoverFilters> =
    TmdbDiscoverTab.entries.associateWith { TmdbDiscoverFilters() }

@HiltViewModel
class TmdbDiscoverViewModel @Inject constructor(
    private val browser: TmdbDiscoverBrowser,
    tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val savedState: TmdbDiscoverStateDataStore
) : ViewModel() {

    /** TMDB Discover replaces the addon catalog Discover only when TMDB and this option are both on. */
    val modeEnabled: StateFlow<Boolean> = tmdbSettingsDataStore.settings
        .map { it.enabled && it.discoverFiltersEnabled }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            tmdbSettingsDataStore.settings.value.let { it.enabled && it.discoverFiltersEnabled }
        )

    private val _uiState = MutableStateFlow(TmdbDiscoverUiState())
    val uiState: StateFlow<TmdbDiscoverUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null
    private var genresJob: Job? = null
    private var entitySearchJob: Job? = null

    fun ensureLoaded() {
        if (_uiState.value.initialized) return
        _uiState.update { it.copy(initialized = true, loading = true) }
        viewModelScope.launch {
            // Reopen on the tab and filters the user left, if any were saved on this device for this profile.
            runCatching { savedState.load() }.getOrNull()?.let { saved ->
                _uiState.update { it.copy(tab = saved.tab, filtersByTab = saved.filtersByTab) }
            }
            loadGenres()
            fetch(reset = true, debounceMs = 0)
        }
    }

    private fun saveState() {
        val state = _uiState.value
        savedState.save(TmdbDiscoverSavedState(state.tab, state.filtersByTab))
    }

    private var trendingPeopleJob: Job? = null

    /** Fills the Cast & crew suggestions the first time that section is opened. */
    fun loadTrendingPeople() {
        if (_uiState.value.trendingPeople.isNotEmpty() || trendingPeopleJob?.isActive == true) return
        trendingPeopleJob = viewModelScope.launch {
            val people = runCatching { browser.trendingPeople() }.getOrDefault(emptyList())
            _uiState.update { it.copy(trendingPeople = people.take(MAX_TRENDING_PEOPLE)) }
        }
    }

    fun selectTab(tab: TmdbDiscoverTab) {
        if (tab == _uiState.value.tab) return
        _uiState.update { it.copy(tab = tab, genres = emptyList()) }
        saveState()
        loadGenres()
        fetch(reset = true, debounceMs = 0)
    }

    /** Applies a filter change to the current tab and refreshes the grid after a short pause. */
    fun updateFilters(transform: (TmdbDiscoverFilters) -> TmdbDiscoverFilters) {
        val state = _uiState.value
        val before = state.filters
        var after = transform(before)
        // A rating sort with no vote floor is filled by one-vote titles, so give it a sensible one.
        if (after.sort == TmdbDiscoverSort.TOP_RATED && before.sort != TmdbDiscoverSort.TOP_RATED &&
            after.minVotes < TmdbDiscoverDefaults.TOP_RATED_MIN_VOTES
        ) {
            after = after.copy(minVotes = TmdbDiscoverDefaults.TOP_RATED_MIN_VOTES)
        }
        if (after == before) return
        val mediaChanged = state.tab.isTv(before) != state.tab.isTv(after)
        if (mediaChanged) {
            // Genre ids differ between movies and TV, and some filters only exist for one of them.
            after = after.copy(includedGenres = emptySet(), excludedGenres = emptySet())
        }
        _uiState.update { it.copy(filtersByTab = it.filtersByTab + (it.tab to after)) }
        saveState()
        if (mediaChanged) {
            _uiState.update { it.copy(genres = emptyList()) }
            loadGenres()
        }
        fetch(reset = true, debounceMs = FILTER_DEBOUNCE_MS)
    }

    fun resetFilters() {
        updateFilters { it.resetKeepingSort() }
    }

    fun loadMore() {
        val state = _uiState.value
        if (!state.hasMore || state.loading || state.loadingMore) return
        fetch(reset = false, debounceMs = 0)
    }

    fun retry() {
        fetch(reset = true, debounceMs = 0)
    }

    fun searchEntities(kind: TmdbEntityKind, query: String) {
        _uiState.update { it.copy(entitySearchQuery = query) }
        entitySearchJob?.cancel()
        if (query.trim().length < 2) {
            _uiState.update { it.copy(entitySearchResults = emptyList(), entitySearchLoading = false) }
            return
        }
        entitySearchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(entitySearchLoading = true) }
            val results = runCatching {
                when (kind) {
                    TmdbEntityKind.COMPANY -> browser.searchCompanies(query)
                    TmdbEntityKind.PERSON -> browser.searchPeople(query)
                    TmdbEntityKind.KEYWORD -> browser.searchKeywords(query)
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                emptyList()
            }
            _uiState.update {
                it.copy(entitySearchResults = results.take(MAX_ENTITY_RESULTS), entitySearchLoading = false)
            }
        }
    }

    fun clearEntitySearch() {
        entitySearchJob?.cancel()
        _uiState.update {
            it.copy(entitySearchQuery = "", entitySearchResults = emptyList(), entitySearchLoading = false)
        }
    }

    private fun loadGenres() {
        genresJob?.cancel()
        val isTv = _uiState.value.isTv
        genresJob = viewModelScope.launch {
            val genres = runCatching { browser.genres(isTv) }.getOrElse { error ->
                if (error is CancellationException) throw error
                emptyList()
            }
            if (_uiState.value.isTv == isTv) {
                _uiState.update { it.copy(genres = genres) }
            }
        }
    }

    private fun fetch(reset: Boolean, debounceMs: Long) {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            if (reset) {
                _uiState.update { it.copy(loading = true, error = null) }
                if (debounceMs > 0) delay(debounceMs)
            } else {
                _uiState.update { it.copy(loadingMore = true) }
            }
            val state = _uiState.value
            val nextPage = if (reset) 1 else state.page + 1
            runCatching { browser.discover(state.tab, state.filters, nextPage) }
                .onSuccess { page ->
                    _uiState.update { current ->
                        val merged = if (reset) page.items else (current.results + page.items).distinctBy { it.id }
                        current.copy(
                            results = merged,
                            page = page.page,
                            hasMore = page.hasMore,
                            totalResults = page.totalResults,
                            loading = false,
                            loadingMore = false,
                            error = null
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _uiState.update {
                        it.copy(
                            loading = false,
                            loadingMore = false,
                            hasMore = if (reset) false else it.hasMore,
                            results = if (reset) emptyList() else it.results,
                            totalResults = if (reset) 0 else it.totalResults,
                            error = error.message ?: "TMDB request failed"
                        )
                    }
                }
        }
    }

    private companion object {
        const val FILTER_DEBOUNCE_MS = 450L
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MAX_ENTITY_RESULTS = 12
        const val MAX_TRENDING_PEOPLE = 20
    }
}
