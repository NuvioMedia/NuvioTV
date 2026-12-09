package com.nuvio.tv.ui.screens.cast

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.domain.model.PersonDetail
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

@HiltViewModel
class CastDetailViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tmdbMetadataService: TmdbMetadataService,
    private val tmdbService: TmdbService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val watchProgressRepository: com.nuvio.tv.domain.repository.WatchProgressRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    private val layoutPreferenceDataStore: com.nuvio.tv.data.local.LayoutPreferenceDataStore,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    val personId: Int = savedStateHandle.get<String>("personId")?.toIntOrNull() ?: 0
    val personName: String = (savedStateHandle.get<String>("personName") ?: "").let { raw ->
        runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }
    private val preferCrew: Boolean = savedStateHandle.get<Boolean>("preferCrew") ?: false

    private val _uiState = MutableStateFlow<CastDetailUiState>(CastDetailUiState.Loading)
    val uiState: StateFlow<CastDetailUiState> = _uiState.asStateFlow()

    private val _watchedMovieIds = MutableStateFlow<Set<String>>(emptySet())
    val watchedMovieIds: StateFlow<Set<String>> = _watchedMovieIds.asStateFlow()
    val watchedSeriesIds: StateFlow<Set<String>> = watchedSeriesStateHolder.fullyWatchedSeriesIds

    // Credit id ("tmdb:123") -> IMDb id. Local history keeps titles under their IMDb id, while
    // TMDB credits carry TMDB ids, so the watched check needs both.
    private val _creditImdbIds = MutableStateFlow<Map<String, String>>(emptyMap())
    val creditImdbIds: StateFlow<Map<String, String>> = _creditImdbIds.asStateFlow()

    // Same setting as the Home hero, so long biographies scroll the same way descriptions do there.
    private val _biographyAutoScrollEnabled = MutableStateFlow(false)
    val biographyAutoScrollEnabled: StateFlow<Boolean> = _biographyAutoScrollEnabled.asStateFlow()

    private val _posterCardCornerRadiusDp = MutableStateFlow(12)
    val posterCardCornerRadiusDp: StateFlow<Int> = _posterCardCornerRadiusDp.asStateFlow()

    init {
        posterOptions.bind(viewModelScope)
        loadPersonDetail()
        observeWatchedStatus()
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardCornerRadiusDp
                .collect { _posterCardCornerRadiusDp.value = it }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.heroDescriptionAutoScrollEnabled
                .collect { _biographyAutoScrollEnabled.value = it }
        }
    }

    private fun observeWatchedStatus() {
        viewModelScope.launch {
            watchProgressRepository.observeWatchedMovieIds()
                .collect { ids -> _watchedMovieIds.value = ids }
        }
    }

    fun retry() {
        _uiState.value = CastDetailUiState.Loading
        loadPersonDetail()
    }

    private fun loadPersonDetail() {
        viewModelScope.launch {
            try {
                val detail = tmdbMetadataService.fetchPersonDetail(
                    personId = personId,
                    preferCrewCredits = preferCrew,
                    language = tmdbSettingsDataStore.settings.first().language
                )
                if (detail != null) {
                    val pattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
                    val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
                    val effectivePattern = com.nuvio.tv.core.poster.patternForScreen(pattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, enabledScreens)
                    val overlaidDetail = if (effectivePattern.isNotBlank()) {
                        detail.copy(
                            movieCredits = detail.movieCredits.withCustomPosterUrls(effectivePattern),
                            tvCredits = detail.tvCredits.withCustomPosterUrls(effectivePattern)
                        )
                    } else detail
                    _uiState.value = CastDetailUiState.Success(overlaidDetail)
                    resolveCreditImdbIds(overlaidDetail)
                } else {
                    _uiState.value = CastDetailUiState.Error(
                        context.getString(R.string.cast_error_load_details_for, personName)
                    )
                }
            } catch (e: Exception) {
                _uiState.value = CastDetailUiState.Error(
                    e.message ?: context.getString(R.string.error_unknown)
                )
            }
        }
    }

    /**
     * Looks up the IMDb id of each credit when history is kept locally. A tracking provider
     * reports TMDB ids alongside IMDb ids, so no lookups are needed while one is active.
     */
    private fun resolveCreditImdbIds(detail: PersonDetail) {
        if (watchProgressRepository.hasActiveTrackingProgressProvider()) return
        viewModelScope.launch {
            val watchedIds = watchProgressRepository.observeWatchedMovieIds().first() +
                watchedSeriesStateHolder.fullyWatchedSeriesIds.value
            if (watchedIds.none { it.startsWith("tt") }) return@launch

            val lookups = Semaphore(CREDIT_IMDB_LOOKUP_CONCURRENCY)
            val resolved = (detail.movieCredits + detail.tvCredits)
                .distinctBy { it.id }
                .map { credit ->
                    async {
                        val tmdbId = credit.id.removePrefix("tmdb:").toIntOrNull()
                            ?: return@async null
                        val mediaType = if (credit.apiType == "movie") "movie" else "tv"
                        val imdbId = lookups.withPermit {
                            runCatching { tmdbService.tmdbToImdb(tmdbId, mediaType) }.getOrNull()
                        }
                        imdbId?.takeIf { it.isNotBlank() }?.let { credit.id to it }
                    }
                }
                .awaitAll()
                .filterNotNull()
                .toMap()
            _creditImdbIds.value = resolved
        }
    }

    private companion object {
        const val CREDIT_IMDB_LOOKUP_CONCURRENCY = 4
    }
}
