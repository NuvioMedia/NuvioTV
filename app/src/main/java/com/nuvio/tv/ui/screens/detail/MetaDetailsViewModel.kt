package com.nuvio.tv.ui.screens.detail

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbMovieCollection
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.repository.AddonEpisodeAirDate
import com.nuvio.tv.data.repository.ImdbEpisodeRatingsRepository
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.repository.TraktCommentsService
import com.nuvio.tv.data.repository.TraktRelatedService
import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.libraryToggleMessage
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.data.simkl.rewatchedCatalogueEpisodesOf
import com.nuvio.tv.data.simkl.simklHistoryRewatchWasRecorded
import com.nuvio.tv.core.tracking.mergeTrackingMembershipWithTabs
import com.nuvio.tv.core.tracking.toggleTrackingMembershipSelection
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.TraktCommentReview
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.isSeriesWithWatchableEpisodes
import com.nuvio.tv.domain.model.isWatchedAsOneItem
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.core.util.isUnreleased
import com.nuvio.tv.core.util.selectEpisodeReleaseValue
import java.time.LocalDate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

private const val TAG = "MetaDetailsViewModel"

/**
 * Whether pressing Back on the full-screen trailer should hand playback back to the
 * detail page as a background trailer instead of stopping it.
 */
internal fun shouldContinueTrailerInBackgroundOnBack(
    isTrailerPlaying: Boolean,
    autoplayEnabled: Boolean,
    playInBackground: Boolean
): Boolean = isTrailerPlaying && autoplayEnabled && playInBackground

internal enum class SeasonSelectionMode {
    FOLLOW_PROGRESS,
    MANUAL,
    ENTRY_EPISODE;

    fun afterEpisodeWatchedChange(): SeasonSelectionMode =
        if (this == ENTRY_EPISODE) FOLLOW_PROGRESS else this
}

@HiltViewModel
class MetaDetailsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val metaRepository: MetaRepository,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val tmdbService: TmdbService,
    private val tmdbMetadataService: TmdbMetadataService,
    private val imdbEpisodeRatingsRepository: ImdbEpisodeRatingsRepository,
    private val mdbListRepository: MDBListRepository,
    private val mdbListSettingsDataStore: MDBListSettingsDataStore,
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val trailerService: TrailerService,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val trailerPlayerPool: com.nuvio.tv.core.player.TrailerPlayerPool,
    private val backgroundTrailerController: com.nuvio.tv.core.player.BackgroundTrailerController,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val traktCommentsService: TraktCommentsService,
    private val traktRelatedService: TraktRelatedService,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val simklRelatedService: com.nuvio.tv.data.simkl.SimklRelatedService,
    private val simklAuthRepository: com.nuvio.tv.data.simkl.SimklAuthRepository,
    private val weTrakrCatalogService: com.nuvio.tv.data.wetrakr.WeTrakrCatalogService,
    private val weTrakrAuthStore: com.nuvio.tv.data.wetrakr.WeTrakrAuthStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val episodeShuffleStore: com.nuvio.tv.data.local.EpisodeShuffleStore,
    private val episodeShuffle: com.nuvio.tv.domain.model.EpisodeShuffle,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val profileManager: ProfileManager,
    private val metaDetailsSessionState: MetaDetailsSessionState,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    private val simklSyncRepository: com.nuvio.tv.data.simkl.SimklSyncRepository,
    private val simklTrackingHistoryWriter: com.nuvio.tv.data.simkl.SimklTrackingHistoryWriter,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val itemId: String = savedStateHandle["itemId"] ?: ""
    private val isServerItem = ServerItemRef.isServerId(itemId)
    private val itemType: String = savedStateHandle["itemType"] ?: ""
    private val preferredAddonBaseUrl: String? = savedStateHandle["addonBaseUrl"]

    private val _uiState = MutableStateFlow(MetaDetailsUiState())
    private val shuffleVisit = System.nanoTime()
    val uiState: StateFlow<MetaDetailsUiState> by lazy {
        combine(
            _uiState, episodeShuffleStore.profiles, watchProgressRepository.continueWatching
        ) { state, profile, progress ->
            applyDetailShuffle(state, profile, progress, episodeShuffle, shuffleVisit, localizedContext)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, _uiState.value)
    }

    private val _posterCardCornerRadiusDp = MutableStateFlow(12)
    val posterCardCornerRadiusDp: StateFlow<Int> = _posterCardCornerRadiusDp.asStateFlow()

    private val localizedContext: Context
        get() = context.withAppLocale()
    val effectiveAutoplayEnabled = playerSettingsDataStore.playerSettings
        .map(StreamAutoPlayPolicy::isEffectivelyEnabled)
        .distinctUntilChanged()

    private var idleTimerJob: Job? = null
    private var listPickerLoadJob: Job? = null
    private var trailerFetchJob: Job? = null
    private var moreLikeThisJob: Job? = null
    private var collectionJob: Job? = null

    val lastFocusedEpisodeIdBySeason = mutableMapOf<Int, String>()
    private var episodeRatingsJob: Job? = null
    private var nextToWatchJob: Job? = null
    private var commentsJob: Job? = null
    private var commentsLoadMoreJob: Job? = null
    private var pendingDefaultLibraryToggle: LibraryEntryInput? = null
    private var mdbListSettingsAtLoad: MDBListSettings? = null

    private var trailerDelayMs = 7000L
    private var trailerAutoplayEnabled = false
    private var trailerPlayInBackground = false
    private var trailerHasPlayed = false
    private var trailerHandoffActive = false
    private var trailerUrlIsExternal = false
    private var handoffTrailerYoutubeKey: String? = null
    private var seasonSelectionMode = SeasonSelectionMode.FOLLOW_PROGRESS

    private var isPlayButtonFocused = false
    private var hideUnreleasedContent = false
    private var commentsSource: CommentsSource? = null
    private var traktAuthenticated = false
    private var weTrakrConnected = false
    private var weTrakrRatingJob: kotlinx.coroutines.Job? = null
    private var moreLikeThisSourcePreference = com.nuvio.tv.data.local.MoreLikeThisSourcePreference.TRAKT

    /** Content ID used for watch-progress and watched-items lookups.
     *  Starts as the navigation [itemId] (which may be "tmdb:123") and is
     *  updated to [Meta.id] once meta loads (typically an IMDB ID like "tt0396375").
     *  This ensures progress is read from the same key it was written under. */
    private val _effectiveContentId = MutableStateFlow(itemId)
    private val seriesBadgeSync =
        SeriesWatchedBadgeSync(viewModelScope, profileManager, watchedSeriesStateHolder, watchProgressRepository)
    private val episodeSources = DetailEpisodeSources(profileManager, watchedItemsPreferences, watchProgressRepository)
    /** The profiles the state's watched episodes and episode progress were read from; null until first read. */
    private var watchedEpisodesProfileId: Int? = null
    private var episodeProgressProfileId: Int? = null
    private val _optimisticMarks = mutableSetOf<Pair<Int, Int>>()
    private val _optimisticUnmarks = mutableSetOf<Pair<Int, Int>>()

    init {
        applyTrailerHandoff()
        posterOptions.bind(viewModelScope)
        observeMetaViewSettings()
        observeTrailerAutoplaySettings()
        observeTraktCommentsAvailability()
        observeLibraryState()
        observeWatchProgress()
        observeMovieResumeProgress()
        observeWatchedEpisodes()
        observeMovieWatched()
        observeRelatedWatchedStatus()
        observeBlurUnwatchedEpisodes()
        observeSeasonPostersEnabled()
        observeBackgroundMode()
        observeEpisodeOptionsOverlayStyle()
        observeOverallRatingsVisibility()
        observeDetailImdbRatingsVisibility()
        viewModelScope.launch {
            layoutPreferenceDataStore.posterCardCornerRadiusDp
                .collect { _posterCardCornerRadiusDp.value = it }
        }
        observeShowFullReleaseDate()
        observeHideUnreleasedContent()
        observeRewatchRuns()
        loadMeta()
    }

    /**
     * Re-derives the play action when the account's rewatch runs change.
     *
     * A run is read from the account and can arrive after the screen has already computed the
     * button, so without this the button would keep offering the old watch position until something
     * else moved.
     */
    private fun observeRewatchRuns() {
        viewModelScope.launch {
            simklSyncRepository.state
                .map { state -> state.snapshot.rewatchRuns }
                .distinctUntilChanged()
                .collectLatest { calculateNextToWatch() }
        }
    }

    /**
     * The episodes the running rewatch of the item has covered, for the marker the episode list draws.
     *
     * Only a run's own episodes are collected; without a run the set is empty and the list draws its
     * marker exactly as it did before rewatches existed.
     */
    private fun refreshRewatchEpisodes() {
        val snapshot = simklSyncRepository.state.value.snapshot
        val run = rewatchRunFor(_uiState.value.meta?.id) ?: rewatchRunFor(_effectiveContentId.value)
        val episodes = run
            ?.let { active -> snapshot.rewatchSessions.rewatchedCatalogueEpisodesOf(active.contentId) }
            .orEmpty()
        _uiState.update { state ->
            if (state.rewatchEpisodes == episodes) state else state.copy(rewatchEpisodes = episodes)
        }
    }

    /** The rewatch run that matches a content id, if the account is in the middle of one. */
    private fun rewatchRunFor(contentId: String?): com.nuvio.tv.core.tracking.RewatchRunPosition? =
        simklSyncRepository.state.value.snapshot.rewatchRuns
            .firstOrNull { run -> run.matches(contentId) }

    private fun observeHideUnreleasedContent() {
        viewModelScope.launch {
            layoutPreferenceDataStore.hideUnreleasedContent
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    hideUnreleasedContent = enabled
                }
        }
    }

    private fun observeMetaViewSettings() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailPageTrailerButtonEnabled
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    _uiState.update { state ->
                        if (state.trailerButtonEnabled == enabled) {
                            state
                        } else {
                            state.copy(trailerButtonEnabled = enabled)
                        }
                    }
                }
        }
    }

    private fun observeTraktCommentsAvailability() {
        viewModelScope.launch {
            traktSettingsDataStore.moreLikeThisSource.collectLatest { source ->
                moreLikeThisSourcePreference = source
            }
        }
        viewModelScope.launch {
            combine(
                traktSettingsDataStore.showMetaComments,
                traktAuthDataStore.isAuthenticated,
                traktSettingsDataStore.showWeTrakrComments,
                weTrakrAuthStore.state,
                profileManager.activeProfileId
            ) { traktEnabled, traktAuth, weTrakrEnabled, weTrakrAuth, profileId ->
                val weTrakrAuthenticated = weTrakrAuth.isAuthenticated && weTrakrAuth.scope.profileId == profileId
                Triple(
                    traktAuth,
                    weTrakrAuthenticated,
                    when {
                        weTrakrEnabled && weTrakrAuthenticated -> CommentsSource.WETRAKR
                        traktEnabled && traktAuth -> CommentsSource.TRAKT
                        else -> null
                    }
                )
            }
                .distinctUntilChanged()
                .collectLatest { (authenticated, weTrakrAuthenticated, source) ->
                    commentsSource = source
                    traktAuthenticated = authenticated
                    weTrakrConnected = weTrakrAuthenticated
                    source?.let { selected -> _uiState.update { it.copy(commentsSource = selected) } }

                    val meta = _uiState.value.meta
                    val shouldShow = source != null && supportsComments(meta)
                    if (!shouldShow) {
                        cancelCommentsRequests()
                    }

                    _uiState.update { state ->
                        if (shouldShow) {
                            if (state.shouldShowCommentsSection) state else state.copy(
                                shouldShowCommentsSection = true
                            )
                        } else {
                            state.copy(
                                comments = emptyList(),
                                commentsCurrentPage = 0,
                                commentsPageCount = 0,
                                isCommentsLoading = false,
                                isCommentsLoadingMore = false,
                                commentsError = null,
                                shouldShowCommentsSection = false,
                                commentsMode = CommentsMode.TITLE,
                                commentsEpisodeTarget = null,
                                selectedComment = null
                            )
                        }
                    }

                    if (meta != null) {
                        loadMoreLikeThisAsync(meta)
                        loadWeTrakrRatingAsync(meta)
                    }

                    if (shouldShow && meta != null) {
                        loadComments(meta)
                    }
                }
        }
    }

    private fun setTrailerPlaybackState(
        isPlaying: Boolean,
        showControls: Boolean,
        hideLogo: Boolean,
        isBackgroundPlaying: Boolean = false
    ) {
        _uiState.update { state ->
            if (state.isTrailerPlaying == isPlaying &&
                state.isBackgroundTrailerPlaying == isBackgroundPlaying &&
                state.showTrailerControls == showControls &&
                state.hideLogoDuringTrailer == hideLogo
            ) {
                state
            } else {
                state.copy(
                    isTrailerPlaying = isPlaying,
                    isBackgroundTrailerPlaying = isBackgroundPlaying,
                    showTrailerControls = showControls,
                    hideLogoDuringTrailer = hideLogo
                )
            }
        }
    }

    private fun updateNextToWatch(nextToWatch: NextToWatch) {
        _uiState.value.meta?.let { meta ->
            metaDetailsSessionState.putNextToWatch(
                profileId = profileManager.activeProfileId.value,
                progressSource = traktSettingsDataStore.watchProgressSource.value.name,
                contentId = _effectiveContentId.value,
                contentType = meta.apiType,
                nextToWatch = nextToWatch
            )
        }
        _uiState.update { state ->
            if (state.nextToWatch == nextToWatch) return@update state
            val nextSeason = nextToWatch.nextSeason
            val meta = state.meta
            val shouldSwitchSeason = seasonSelectionMode == SeasonSelectionMode.FOLLOW_PROGRESS &&
                nextSeason != null &&
                nextSeason != state.selectedSeason &&
                meta != null &&
                state.seasons.contains(nextSeason)
            if (shouldSwitchSeason) {
                state.copy(
                    nextToWatch = nextToWatch,
                    selectedSeason = nextSeason,
                    episodesForSeason = getEpisodesForSeason(meta, nextSeason)
                )
            } else {
                state.copy(nextToWatch = nextToWatch)
            }
        }
    }

    private fun observeTrailerAutoplaySettings() {
        viewModelScope.launch {
            trailerSettingsDataStore.settings.collectLatest { settings ->
                trailerAutoplayEnabled = settings.enabled
                trailerDelayMs = settings.delaySeconds * 1000L
                trailerPlayInBackground = settings.playInBackground
                _uiState.update { state ->
                    if (state.pauseBackgroundTrailerOnScroll == settings.pauseOnScroll) {
                        state
                    } else {
                        state.copy(pauseBackgroundTrailerOnScroll = settings.pauseOnScroll)
                    }
                }
                if (!settings.enabled) {
                    idleTimerJob?.cancel()
                }
            }
        }
    }

    fun onEvent(event: MetaDetailsEvent) {
        when (event) {
            is MetaDetailsEvent.OnSeasonSelected -> selectSeason(event.season)
            is MetaDetailsEvent.OnEpisodeClick -> { /* Navigate to stream */ }
            is MetaDetailsEvent.OnCommentsModeSelected -> selectCommentsMode(event.mode)
            is MetaDetailsEvent.OnCommentsEpisodeSelected -> selectCommentsEpisode(event.video)
            MetaDetailsEvent.OnPlayClick -> { /* Start playback */ }
            MetaDetailsEvent.OnToggleLibrary -> toggleLibrary()
            MetaDetailsEvent.OnRetry -> loadMeta()
            MetaDetailsEvent.OnRetryComments -> _uiState.value.meta?.let { loadComments(it, forceRefresh = true) }
            MetaDetailsEvent.OnLoadMoreComments -> loadMoreComments()
            is MetaDetailsEvent.OnCommentSelected -> openCommentOverlay(event.review)
            is MetaDetailsEvent.OnAdvanceCommentOverlay -> advanceCommentOverlay(event.direction)
            MetaDetailsEvent.OnDismissCommentOverlay -> dismissCommentOverlay()
            MetaDetailsEvent.OnBackPress -> { /* Handle in screen */ }
            MetaDetailsEvent.OnUserInteraction -> handleUserInteraction()
            MetaDetailsEvent.OnPlayButtonFocused -> handlePlayButtonFocused()
            MetaDetailsEvent.OnTrailerButtonClick -> handleTrailerButtonClick()
            MetaDetailsEvent.OnTrailerEnded -> handleTrailerEnded()
            MetaDetailsEvent.OnTrailerBackPress -> handleTrailerBackPress()
            is MetaDetailsEvent.OnSharedTrailerSelected -> handleSharedTrailerSelected(event.trailer)
            MetaDetailsEvent.OnDismissSharedTrailer -> dismissSharedTrailerOverlay()
            MetaDetailsEvent.OnRetrySharedTrailer -> retrySharedTrailer()
            MetaDetailsEvent.OnToggleMovieWatched -> toggleMovieWatched()
            is MetaDetailsEvent.OnToggleEpisodeWatched -> toggleEpisodeWatched(event.video)
            is MetaDetailsEvent.OnMarkEpisodeRewatched -> markEpisodeRewatched(event.video)
            is MetaDetailsEvent.OnUnmarkEpisodeRewatched -> unmarkEpisodeRewatched(event.video)
            is MetaDetailsEvent.OnMarkSeasonWatched -> markSeasonWatched(event.season)
            is MetaDetailsEvent.OnMarkSeasonUnwatched -> markSeasonUnwatched(event.season)
            is MetaDetailsEvent.OnMarkPreviousEpisodesWatched -> markPreviousEpisodesWatched(event.video)
            is MetaDetailsEvent.OnMarkPreviousSeasonsWatched -> markPreviousSeasonsWatched(event.season)
            MetaDetailsEvent.OnLibraryLongPress -> openListPicker()
            is MetaDetailsEvent.OnPickerMembershipToggled -> togglePickerMembership(event.listKey)
            MetaDetailsEvent.OnPickerSave -> savePickerMembership()
            MetaDetailsEvent.OnPickerDismiss -> dismissListPicker()
            MetaDetailsEvent.OnRemovalConfirmed -> confirmPickerRemoval()
            MetaDetailsEvent.OnRemovalCancelled -> cancelPickerRemoval()
            is MetaDetailsEvent.OnShowMessage -> showMessage(event.message, event.isError)
            MetaDetailsEvent.OnClearMessage -> clearMessage()
            MetaDetailsEvent.OnLifecyclePause -> handleLifecyclePause()
        }
    }

    private fun observeLibraryState() {
        viewModelScope.launch {
            libraryRepository.sourceMode
                .distinctUntilChanged()
                .collectLatest { sourceMode ->
                    _uiState.update { state ->
                        if (state.librarySourceMode == sourceMode) {
                            state
                        } else {
                            state.copy(librarySourceMode = sourceMode)
                        }
                    }
                }
        }

        viewModelScope.launch {
            libraryRepository.membershipListTabs
                .distinctUntilChanged()
                .collectLatest { tabs ->
                _uiState.update { state ->
                    val selectedMembership = state.pickerMembership
                    val filteredMembership = if (selectedMembership.isEmpty()) {
                        selectedMembership
                    } else {
                        tabs.associate { tab -> tab.key to (selectedMembership[tab.key] == true) }
                    }
                    if (state.libraryListTabs == tabs &&
                        state.pickerMembership == filteredMembership
                    ) {
                        state
                    } else {
                        state.copy(
                            libraryListTabs = tabs,
                            pickerMembership = filteredMembership
                        )
                    }
                }
            }
        }

        // Observe library/watchlist on the *same* (id, type) pair that
        // `toggleLibrary` writes via `meta.toLibraryEntryInput()`. Falling back
        // to navigation (itemId, itemType) until meta loads keeps the button
        // responsive but pre-meta (when toggle is unavailable anyway).
        val canonicalKey = _uiState
            .map { state ->
                val id = state.meta?.id?.takeIf { it.isNotBlank() } ?: itemId
                val type = state.meta?.apiType?.takeIf { it.isNotBlank() } ?: itemType
                id to type
            }
            .distinctUntilChanged()

        viewModelScope.launch {
            canonicalKey
                .flatMapLatest { (id, type) -> libraryRepository.isInLibrary(itemId = id, itemType = type) }
                .distinctUntilChanged()
                .collectLatest { inLibrary ->
                    _uiState.update { state ->
                        if (state.isInLibrary == inLibrary) state else state.copy(isInLibrary = inLibrary)
                    }
                }
        }

        viewModelScope.launch {
            canonicalKey
                .flatMapLatest { (id, type) -> libraryRepository.isInWatchlist(itemId = id, itemType = type) }
                .distinctUntilChanged()
                .collectLatest { inWatchlist ->
                    _uiState.update { state ->
                        if (state.isInWatchlist == inWatchlist) state else state.copy(isInWatchlist = inWatchlist)
                    }
                }
        }
    }

    private fun observeWatchProgress() {
        if (itemType.lowercase() == "movie") return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                if (itemType.equals("other", ignoreCase = true)) {
                    // For "other" type, videos lack season/episode.
                    // Build progress map by matching video IDs to their
                    // position in the meta video list.
                    episodeSources.resolvedProfile { _ -> watchProgressRepository.allProgress }.map { (profileId, allProgress) ->
                        val meta = _uiState.value.meta
                        val videos = meta?.videos ?: emptyList()
                        val progressByVideoId = allProgress
                            .filter { it.contentId == cid }
                            .associateBy { it.videoId }
                        val result = mutableMapOf<Pair<Int, Int>, WatchProgress>()
                        videos.forEachIndexed { index, video ->
                            val progress = progressByVideoId[video.id]
                            if (progress != null) {
                                // Use synthetic season=1, episode=index+1 as key
                                result[1 to (index + 1)] = progress
                            }
                        }
                        ProfileScoped(profileId, result as Map<Pair<Int, Int>, WatchProgress>)
                    }
                } else {
                    episodeSources.episodeProgress(cid)
                }
            }
                .distinctUntilChanged()
                .collectLatest { (profileId, progressMap) ->
                episodeProgressProfileId = profileId
                _uiState.update { state ->
                    if (state.episodeProgressMap == progressMap) {
                        state
                    } else {
                        state.copy(episodeProgressMap = progressMap)
                    }
                }
                revalidateLocalWatchedEpisodesAgainstActiveProvider(profileId, progressMap)
                // Recalculate next to watch when progress changes
                reevaluateSeriesWatchedBadge()
                calculateNextToWatch()
            }
        }
    }

    private fun observeMovieResumeProgress() {
        if (!itemType.equals("movie", ignoreCase = true)) return

        viewModelScope.launch {
            _effectiveContentId
                .flatMapLatest { contentId -> watchProgressRepository.getProgress(contentId) }
                .distinctUntilChanged()
                .collectLatest { calculateNextToWatch() }
        }
    }

    /**
     * Unmarks [profileId]'s locally watched episodes that the active provider's [providerProgressMap] does not
     * have as completed. [providerProgressMap] was read for [profileId]; nothing runs once another profile is
     * active, so one profile's episodes are never pruned by another profile's provider map.
     */
    private fun revalidateLocalWatchedEpisodesAgainstActiveProvider(
        profileId: Int,
        providerProgressMap: Map<Pair<Int, Int>, WatchProgress>
    ) {
        if (itemType.equals("other", ignoreCase = true)) return
        if (itemType.equals("movie", ignoreCase = true)) return
        if (providerProgressMap.isEmpty()) return
        val hasCompletedEntries = providerProgressMap.values.any { it.isCompleted() }
        if (!hasCompletedEntries) return
        if (profileManager.activeProfileId.value != profileId) return

        viewModelScope.launch(Dispatchers.IO) {
            if (!watchProgressRepository.activeProviderOwnsCompletedHistoryProjection()) return@launch
            if (profileManager.activeProfileId.value != profileId) return@launch

            val contentId = _effectiveContentId.value
            val localWatched = watchedItemsPreferences
                .getWatchedEpisodesForContent(contentId, profileId)
                .first()
            if (profileManager.activeProfileId.value != profileId) return@launch
            if (localWatched.isEmpty()) return@launch

            val staleEpisodes = localWatched.filter { (season, episode) ->
                val providerEntry = providerProgressMap[season to episode]
                providerEntry == null || !providerEntry.isCompleted()
            }

            if (staleEpisodes.isNotEmpty()) {
                Log.d(TAG, "revalidateWatchedEpisodes: pruning ${staleEpisodes.size} stale entries for $contentId")
                watchedItemsPreferences.unmarkAsWatchedBatch(
                    contentId = contentId,
                    episodes = staleEpisodes.toList(),
                    profileId = profileId
                )
            }
        }
    }

    private fun observeWatchedEpisodes() {
        if (itemType.lowercase() == "movie") return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                combine(
                    episodeSources.watchedEpisodes(cid),
                    _uiState.map { it.meta?.videos }.distinctUntilChanged(),
                ) { (profileId, episodes), videos ->
                    val (localWatched, progressMap) = episodes
                    val fromProgress = progressMap.filterValues { it.isCompleted() }.keys
                    val merged = (localWatched + fromProgress).toMutableSet()
                    // Remove optimistic unmarks — episodes the user just batch-unmarked
                    // that may still linger in localWatched/fromProgress briefly.
                    merged -= _optimisticUnmarks
                    if (videos.isNullOrEmpty()) return@combine ProfileScoped(profileId, merged as Set<Pair<Int, Int>>)
                    for (video in videos) {
                        val s = video.season ?: continue
                        val e = video.episode ?: continue
                        val key = s to e
                        val watchedByVideoId = watchProgressRepository.isWatchedByVideoId(video.id, e)
                        val isWatched = resolveEpisodeWatchedState(
                            currentlyWatched = key in merged,
                            completedByProgress = key in fromProgress,
                            optimisticallyMarked = key in _optimisticMarks,
                            optimisticallyUnmarked = key in _optimisticUnmarks,
                            watchedByVideoId = watchedByVideoId
                        )
                        if (isWatched) merged += key else merged -= key
                    }
                    ProfileScoped(profileId, merged as Set<Pair<Int, Int>>)
                }
            }
                // With the profile: a switch to a profile with the same episodes still emits.
                .distinctUntilChanged()
                .collectLatest { (profileId, watchedSet) ->
                watchedEpisodesProfileId = profileId
                _uiState.update { state ->
                    if (state.watchedEpisodes == watchedSet) {
                        state
                    } else {
                        state.copy(watchedEpisodes = watchedSet)
                    }
                }
                reevaluateSeriesWatchedBadge()
                calculateNextToWatch()
            }
        }
        // Re-calculate next-to-watch when "furthest episode" preference changes
        viewModelScope.launch {
            layoutPreferenceDataStore.nextUpFromFurthestEpisode
                .collectLatest {
                    calculateNextToWatch()
                }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeMovieWatched() {
        if (isSeriesLikeType(itemType)) return
        viewModelScope.launch {
            _effectiveContentId.flatMapLatest { cid ->
                _uiState.map { it.meta?.imdbId?.takeIf { id -> id != cid && id.isNotBlank() } }
                    .distinctUntilChanged()
                    .flatMapLatest { videoId ->
                        watchProgressRepository.isWatched(cid, videoId = videoId)
                    }
            }
                .distinctUntilChanged()
                .collectLatest { watched ->
                _uiState.update { state ->
                    if (state.isMovieWatched == watched) state else state.copy(isMovieWatched = watched)
                }
            }
        }
    }

    private fun observeBlurUnwatchedEpisodes() {
        viewModelScope.launch {
            layoutPreferenceDataStore.blurUnwatchedEpisodes
                .distinctUntilChanged()
                .collectLatest { enabled ->
                _uiState.update { state ->
                    if (state.blurUnwatchedEpisodes == enabled) state else state.copy(blurUnwatchedEpisodes = enabled)
                }
                }
        }
    }

    private fun observeSeasonPostersEnabled() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailSeasonPostersEnabled
                .distinctUntilChanged()
                .collectLatest { enabled ->
                    _uiState.update { state ->
                        if (state.seasonPostersEnabled == enabled) state else state.copy(seasonPostersEnabled = enabled)
                    }
                }
        }
    }

    private fun observeBackgroundMode() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailBackgroundMode
                .distinctUntilChanged()
                .collectLatest { mode ->
                    _uiState.update { state ->
                        if (state.backgroundMode == mode) state else state.copy(backgroundMode = mode)
                    }
                }
        }
    }

    private fun observeEpisodeOptionsOverlayStyle() {
        viewModelScope.launch {
            layoutPreferenceDataStore.episodeOptionsOverlayStyle
                .distinctUntilChanged()
                .collectLatest { style ->
                    _uiState.update { state ->
                        if (state.episodeOptionsOverlayStyle == style) {
                            state
                        } else {
                            state.copy(episodeOptionsOverlayStyle = style)
                        }
                    }
                }
        }
    }

    suspend fun setEpisodeShuffle(settings: com.nuvio.tv.domain.model.EpisodeShuffleSettings): Boolean {
        val meta = uiState.value.meta ?: return false
        val profileId = profileManager.activeProfileId.value
        val previous = uiState.value.episodeShuffle
        return try {
            episodeShuffleStore.save(meta.id, settings, profileId)
            if (profileManager.activeProfileId.value != profileId) return false
            if (previous.enabled != settings.enabled || (settings.enabled && previous.includeWatched != settings.includeWatched)) {
                val message = when {
                    !settings.enabled -> R.string.shuffle_disabled
                    settings.includeWatched -> R.string.shuffle_enabled_all
                    else -> R.string.shuffle_enabled_unwatched
                }
                showMessage(localizedContext.getString(message))
            }
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            showMessage(localizedContext.getString(R.string.shuffle_save_failed), isError = true)
            false
        }
    }

    private fun observeDetailImdbRatingsVisibility() {
        viewModelScope.launch {
            layoutPreferenceDataStore.detailImdbRatingsVisibility
                .distinctUntilChanged()
                .collectLatest { visibility ->
                    _uiState.update { state ->
                        if (state.detailImdbRatingsVisibility == visibility) {
                            state
                        } else {
                            state.copy(detailImdbRatingsVisibility = visibility)
                        }
                    }
                }
        }
    }

    private fun observeOverallRatingsVisibility() {
        viewModelScope.launch {
            layoutPreferenceDataStore.homeImdbRatingsVisibility
                .distinctUntilChanged()
                .collectLatest { visibility ->
                    _uiState.update { state ->
                        if (state.overallRatingsVisibility == visibility) {
                            state
                        } else {
                            state.copy(overallRatingsVisibility = visibility)
                        }
                    }
                }
        }
    }

    private fun observeRelatedWatchedStatus() {
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(
                watchProgressRepository.observeWatchedMovieIds(),
                watchedSeriesStateHolder.fullyWatchedSeriesIds
            ) { movieIds, seriesIds ->
                buildMap {
                    movieIds.forEach { id -> put("${id}|movie", true) }
                    seriesIds.forEach { id -> put("${id}|series", true) }
                }
            }.distinctUntilChanged().collect { status ->
                _uiState.update { state ->
                    if (state.relatedWatchedStatus == status) state else state.copy(relatedWatchedStatus = status)
                }
            }
        }
    }

    private fun observeShowFullReleaseDate() {
        viewModelScope.launch {
            layoutPreferenceDataStore.showFullReleaseDate
                .distinctUntilChanged()
                .collectLatest { enabled ->
                _uiState.update { state ->
                    if (state.showFullReleaseDate == enabled) state else state.copy(showFullReleaseDate = enabled)
                }
            }
        }
    }

    private fun loadMeta() {
        viewModelScope.launch {
            cancelCommentsRequests()
            val mdbListSettings = mdbListSettingsDataStore.settings.first()
            mdbListSettingsAtLoad = mdbListSettings
            val isMdbListActive = mdbListRepository.isAvailable(mdbListSettings)
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    episodeImdbRatings = emptyMap(),
                    isEpisodeRatingsLoading = false,
                    episodeRatingsError = null,
                    mdbListRatings = null,
                    isMdbListRatingsActive = isMdbListActive,
                    tmdbRating = null,
                    weTrakrRating = null,
                    moreLikeThis = emptyList(),
                    moreLikeThisSource = null,
                    collection = emptyList(),
                    collectionName = null,
                    comments = emptyList(),
                    commentsCurrentPage = 0,
                    commentsPageCount = 0,
                    isCommentsLoading = false,
                    isCommentsLoadingMore = false,
                    commentsError = null,
                    shouldShowCommentsSection = false,
                    commentsMode = CommentsMode.TITLE,
                    commentsEpisodeTarget = null,
                    selectedComment = null,
                    isSharedTrailerOverlayVisible = false,
                    isSharedTrailerLoading = false,
                    sharedTrailerUrl = null,
                    sharedTrailerAudioUrl = null,
                    sharedTrailerErrorMessage = null,
                    selectedSharedTrailer = null
                )
            }

            val metaLookupId = resolveMetaLookupId(itemId = itemId, itemType = itemType)
            // Update effective content ID as early as possible so watch-progress
            // observers use the canonical (usually IMDB) ID, not the navigation ID.
            if (metaLookupId != itemId) {
                _effectiveContentId.value = metaLookupId
            }
            val preferExternal = layoutPreferenceDataStore.preferExternalMetaAddonDetail.first()

            if (preferExternal) {
                // 1) Try meta addons first
                metaRepository.getMetaFromAllAddons(type = itemType, id = metaLookupId).collect { result ->
                    when (result) {
                        is NetworkResult.Success -> {
                            applyMetaWithEnrichment(result.data)
                        }
                        is NetworkResult.Error -> {
                            // 2) Fallback: try originating addon if meta addons failed
                            val preferred = preferredAddonBaseUrl?.takeIf { it.isNotBlank() }
                            val preferredMeta: Meta? = preferred?.let { baseUrl ->
                                when (val fallbackResult = metaRepository.getMeta(addonBaseUrl = baseUrl, type = itemType, id = metaLookupId)
                                    .first { it !is NetworkResult.Loading }) {
                                    is NetworkResult.Success -> fallbackResult.data
                                    else -> null
                                }
                            }

                            if (preferredMeta != null) {
                                applyMetaWithEnrichment(preferredMeta)
                            } else if (tryApplyTmdbFallbackMeta()) {
                                Unit
                            } else {
                                val errorMsg = buildMetaLoadErrorMessage(result.message, metaLookupId)
                                _uiState.update { it.copy(isLoading = false, error = errorMsg) }
                            }
                        }
                        NetworkResult.Loading -> {
                            _uiState.update { it.copy(isLoading = true) }
                        }
                    }
                }
            } else {
                // Original: prefer catalog addon
                val preferred = preferredAddonBaseUrl?.takeIf { it.isNotBlank() }
                val preferredMeta: Meta? = preferred?.let { baseUrl ->
                    when (val result = metaRepository.getMeta(addonBaseUrl = baseUrl, type = itemType, id = metaLookupId)
                        .first { it !is NetworkResult.Loading }) {
                        is NetworkResult.Success -> result.data
                        else -> null
                    }
                }

                if (preferredMeta != null) {
                    applyMetaWithEnrichment(preferredMeta)
                } else {
                    metaRepository.getMetaFromAllAddons(type = itemType, id = metaLookupId).collect { result ->
                        when (result) {
                            is NetworkResult.Success -> {
                                applyMetaWithEnrichment(result.data)
                            }
                            is NetworkResult.Error -> {
                                if (!tryApplyTmdbFallbackMeta()) {
                                    val errorMsg = buildMetaLoadErrorMessage(result.message, metaLookupId)
                                    _uiState.update { it.copy(isLoading = false, error = errorMsg) }
                                }
                            }
                            NetworkResult.Loading -> {
                                _uiState.update { it.copy(isLoading = true) }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun tryApplyTmdbFallbackMeta(): Boolean {
        val tmdbId = itemId
            .takeIf { it.startsWith("tmdb:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.substringBefore(':')
            ?.toIntOrNull()
            ?: return false
        val type = ContentType.fromString(itemType)
        val settings = tmdbSettingsDataStore.settings.first()
        val enrichment = tmdbMetadataService.fetchEnrichment(
            tmdbId = tmdbId.toString(),
            contentType = type,
            language = settings.language
        ) ?: return false
        val meta = Meta(
            id = itemId,
            type = type,
            rawType = itemType,
            name = enrichment.localizedTitle ?: enrichment.originalTitle
                ?: context.getString(R.string.detail_tmdb_fallback_title, tmdbId),
            poster = enrichment.poster,
            posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER,
            background = enrichment.backdrop,
            logo = enrichment.logo,
            description = enrichment.description,
            releaseInfo = enrichment.releaseInfo,
            status = enrichment.status,
            imdbRating = enrichment.rating?.toFloat(),
            genres = enrichment.genres,
            runtime = enrichment.runtimeMinutes?.toString(),
            director = enrichment.director,
            writer = enrichment.writer,
            cast = enrichment.castMembers.map { it.name },
            castMembers = enrichment.castMembers,
            videos = emptyList(),
            productionCompanies = enrichment.productionCompanies,
            networks = enrichment.networks,
            ageRating = enrichment.ageRating,
            country = enrichment.countries?.joinToString(", "),
            awards = null,
            language = enrichment.language,
            links = emptyList(),
            // Honor the "Disable Trailers in TMDB Enrichment" toggle even on
            // this synthetic fallback meta (issue #1647). The main enrichment
            // merge at the bottom of applyMetaWithEnrichment already gates on
            // settings.useTrailers; without the same gate here, the fallback
            // path would smuggle TMDB trailers in unconditionally.
            trailers = if (settings.useTrailers) enrichment.trailers else emptyList()
        )
        applyMetaWithEnrichment(meta)
        return true
    }

    private suspend fun resolveMetaLookupId(itemId: String, itemType: String): String {
        val raw = itemId.trim()
        if (!raw.startsWith("tmdb:", ignoreCase = true)) return raw

        val tmdbNumericId = raw
            .substringAfter(':', missingDelimiterValue = "")
            .substringBefore(':')
            .toIntOrNull()
            ?: return raw

        // Use a short timeout so a blocked TMDB API doesn't stall the detail screen.
        return kotlinx.coroutines.withTimeoutOrNull(5_000L) {
            tmdbService.tmdbToImdb(tmdbNumericId, itemType)
        }
            ?.takeIf { it.isNotBlank() }
            ?: raw
    }

    private fun buildMetaLoadErrorMessage(originalMessage: String?, lookupId: String): String {
        val base = originalMessage ?: "Failed to load metadata"
        return "$base\n\nID: $lookupId"
    }

    private fun syncEffectiveContentId(meta: Meta) {
        if (meta.id.isNotBlank() && meta.id != itemId) {
            val currentIsImdb = _effectiveContentId.value.startsWith("tt")
            val newIsImdb = meta.id.startsWith("tt")
            if (!currentIsImdb || newIsImdb) {
                _effectiveContentId.value = meta.id
            }
        }
    }

    private fun applyMeta(
        meta: Meta,
        initialNextToWatch: NextToWatch?,
        cachedMdbListRatings: CachedMdbListRatings?
    ) {
        // Update the effective content ID so watch-progress observers pick up
        // the canonical ID (e.g. IMDB "tt0396375") instead of the navigation ID
        // (which may be "tmdb:13836").  Don't downgrade from an IMDB ID to a
        // less canonical one (e.g. tmdb:) — Trakt stores progress under IMDB.
        syncEffectiveContentId(meta)

        val seasons = if (meta.apiType.equals("tv", ignoreCase = true)) {
            meta.videos
                .filter { it.season != null || it.episode != null }
                .map { it.season ?: 0 }
                .distinct()
                .sorted()
        } else {
            meta.videos
                .mapNotNull { it.season }
                .distinct()
                .sorted()
                .ifEmpty {
                    // For "other" type content videos lack season/episode numbers.
                    // Treat them as a single virtual season so the episodes UI can display them.
                    if (meta.videos.isNotEmpty()) listOf(1) else emptyList()
                }
        }

        val defaultEpisodeSeason = findPreferredDefaultEpisode(meta)?.season
        // Prefer addon-specified default episode season, otherwise first regular season (> 0), fallback to season 0 (specials)
        val selectedSeason = defaultEpisodeSeason
            ?.takeIf { it in seasons }
            ?: seasons.firstOrNull { it > 0 }
            ?: seasons.firstOrNull()
            ?: 1
        val episodesForSeason = getEpisodesForSeason(meta, selectedSeason)

        _uiState.update {
            // If nextToWatch already set a season (from pre-computed remap), prefer it
            // over the default season selection.
            val effectiveNextToWatch = initialNextToWatch ?: it.nextToWatch
            val effectiveSeason = effectiveNextToWatch?.nextSeason
                ?.takeIf { s -> s in seasons }
                ?: selectedSeason
            val effectiveEpisodes = if (effectiveSeason != selectedSeason) {
                getEpisodesForSeason(meta, effectiveSeason)
            } else {
                episodesForSeason
            }
            it.copy(
                isLoading = false,
                meta = meta,
                seasons = seasons,
                selectedSeason = effectiveSeason,
                episodesForSeason = effectiveEpisodes,
                nextToWatch = effectiveNextToWatch,
                error = null,
                commentsEpisodeTarget = null,
                shouldShowCommentsSection = commentsSource != null && supportsComments(meta),
                mdbListRatings = cachedMdbListRatings?.ratings ?: it.mdbListRatings,
                mdbListRatingOrder = cachedMdbListRatings?.order ?: it.mdbListRatingOrder
            )
        }

        // Calculate next to watch after meta is loaded
        reevaluateSeriesWatchedBadge()

        // Start fetching trailer after meta is loaded
        fetchTrailerUrl()

        if (commentsSource != null && supportsComments(meta)) {
            loadComments(meta)
        }
    }

    private suspend fun applyMetaWithEnrichment(meta: Meta) {
        if (!isServerItem) loadMoreLikeThisAsync(meta)
        if (!isServerItem) loadWeTrakrRatingAsync(meta)
        val enriched = if (isServerItem) meta else enrichMeta(meta)

        syncEffectiveContentId(enriched)
        val cachedNextToWatch = metaDetailsSessionState.getNextToWatch(
            profileId = profileManager.activeProfileId.value,
            progressSource = traktSettingsDataStore.watchProgressSource.value.name,
            contentId = _effectiveContentId.value,
            contentType = enriched.apiType
        )?.resolveForMeta(enriched)

        // Home rows usually fetched this title's ratings already. Showing them with the meta avoids a second
        // layout and draw of the hero when they would land a moment later, which froze a playing trailer.
        val cachedMdbListRatings = if (isServerItem) null else cachedMdbListRatings(enriched)
        val detailMeta = withHandoffTrailer(enriched)
        if (trailerHandoffActive) withContext(Dispatchers.Default) { detailMeta.watchableEpisodes() }
        applyMeta(
            meta = detailMeta,
            initialNextToWatch = cachedNextToWatch,
            cachedMdbListRatings = cachedMdbListRatings
        )

        val contentId = _effectiveContentId.value

        // Ratings don't depend on watch progress, so start them before the remote
        // progress wait below, which can take long or never finish if the sync keeps failing.
        if (!isServerItem) {
            loadEpisodeRatingsAsync(enriched)
            if (cachedMdbListRatings == null) viewModelScope.launch { loadMDBListRatings(enriched) }
        }

        // The resolved profile's episodes: until it is resolved the active profile is the default 1.
        profileManager.activeProfileReady.first { it }
        // Wait for that profile's remote progress provider (Simkl/Trakt) to finish its initial load: the one
        // its own settings resolve to, not a provider still left from the default or previous profile.
        val episodesProfileId = profileManager.activeProfileId.flatMapLatest { profileId ->
            watchProgressRepository.observeRemoteProgressLoaded(profileId).map { loaded -> profileId.takeIf { loaded } }
        }.filterNotNull().first()

        // After remote is loaded, getAllEpisodeProgress may start with an onStart{emptyMap()}
        // then emit real data. Take the first non-empty emission, or fallback to empty after timeout.
        val progressDeferred = viewModelScope.async {
            val flow = watchProgressRepository.getAllEpisodeProgress(contentId, episodesProfileId)
            // Try to get a non-empty result within 150ms; fall back to whatever is available.
            withTimeoutOrNull(150L) {
                flow.first { it.isNotEmpty() }
            } ?: flow.first()
        }
        val watchedDeferred = viewModelScope.async {
            watchedItemsPreferences.getWatchedEpisodesForContent(contentId, episodesProfileId).first()
        }
        val progressMap = progressDeferred.await()
        val watchedEpisodes = watchedDeferred.await()
        val precomputedNextToWatch = computeNextToWatch(enriched, progressMap, watchedEpisodes)
        updateNextToWatch(precomputedNextToWatch)
    }

    private fun NextToWatch.resolveForMeta(meta: Meta): NextToWatch? {
        val isSeries = isSeriesLikeType(meta.apiType)
        if (!isSeries) return copy(nextVideoId = meta.id)

        val matchingEpisode = if (nextSeason != null && nextEpisode != null) {
            meta.videos.firstOrNull { video ->
                video.season == nextSeason && video.episode == nextEpisode
            }
        } else {
            nextVideoId?.let { id -> meta.videos.firstOrNull { it.id == id } }
        } ?: return null

        return copy(nextVideoId = matchingEpisode.id)
    }

    private fun loadComments(meta: Meta, forceRefresh: Boolean = false) {
        if (commentsSource == null || !supportsComments(meta)) {
            cancelCommentsRequests()
            _uiState.update { state ->
                state.copy(
                    comments = emptyList(),
                    commentsCurrentPage = 0,
                    commentsPageCount = 0,
                    isCommentsLoading = false,
                    isCommentsLoadingMore = false,
                    commentsError = null,
                    shouldShowCommentsSection = false,
                    commentsMode = CommentsMode.TITLE,
                    commentsEpisodeTarget = null,
                    selectedComment = null
                )
            }
            return
        }

        commentsJob?.cancel()
        commentsLoadMoreJob?.cancel()
        commentsJob = viewModelScope.launch {
            _uiState.update { state ->
                if (state.meta == null || state.meta.id != meta.id) {
                    state
                } else {
                    state.copy(
                        comments = emptyList(),
                        commentsCurrentPage = 0,
                        commentsPageCount = 0,
                        isCommentsLoading = true,
                        isCommentsLoadingMore = false,
                        commentsError = null,
                        shouldShowCommentsSection = true,
                        selectedComment = if (forceRefresh) null else state.selectedComment
                    )
                }
            }

            try {
                val page = fetchCommentsPage(meta, page = 1, forceRefresh = forceRefresh)

                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            comments = page.items,
                            commentsCurrentPage = page.currentPage,
                            commentsPageCount = page.pageCount,
                            isCommentsLoading = false,
                            isCommentsLoadingMore = false,
                            commentsError = null,
                            shouldShowCommentsSection = true,
                            selectedComment = state.selectedComment?.let { selected ->
                                page.items.firstOrNull { it.id == selected.id }
                            }
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to load Trakt comments for ${meta.id}: ${error.message}")
                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            comments = emptyList(),
                            commentsCurrentPage = 0,
                            commentsPageCount = 0,
                            isCommentsLoading = false,
                            isCommentsLoadingMore = false,
                            commentsError = localizedContext.getString(
                                if (commentsSource == CommentsSource.WETRAKR) R.string.detail_comments_error_wetrakr else R.string.detail_comments_error
                            ),
                            shouldShowCommentsSection = true
                        )
                    }
                }
            }
        }
    }

    private suspend fun fetchCommentsPage(meta: Meta, page: Int, forceRefresh: Boolean = false) =
        if (commentsSource == CommentsSource.WETRAKR) {
            weTrakrCatalogService.getCommentsPage(
                meta = meta,
                fallbackItemId = itemId,
                fallbackItemType = itemType,
                targetEpisode = currentCommentsEpisodeTarget(meta),
                page = page,
                forceRefresh = forceRefresh
            )
        } else {
            traktCommentsService.getCommentsPage(
                meta = meta,
                fallbackItemId = itemId,
                fallbackItemType = itemType,
                targetEpisode = currentCommentsEpisodeTarget(meta),
                page = page,
                forceRefresh = forceRefresh
            )
        }

    private fun supportsComments(meta: Meta?): Boolean {
        if (meta == null || isServerItem) return false
        return when (meta.type) {
            ContentType.MOVIE -> true
            ContentType.SERIES, ContentType.TV -> true
            else -> meta.apiType in listOf("movie", "series", "tv", "show")
        }
    }

    private fun loadMoreComments(selectNextAfterLoad: Boolean = false) {
        val state = _uiState.value
        val meta = state.meta ?: return
        if (commentsSource == null || !supportsComments(meta)) return
        if (state.isCommentsLoading || state.isCommentsLoadingMore || state.commentsCurrentPage == 0) return
        if (state.commentsPageCount > 0 && state.commentsCurrentPage >= state.commentsPageCount) return

        val nextPage = state.commentsCurrentPage + 1
        val currentLastCommentId = state.comments.lastOrNull()?.id
        val selectedCommentId = state.selectedComment?.id

        commentsLoadMoreJob?.cancel()
        commentsLoadMoreJob = viewModelScope.launch {
            _uiState.update { current ->
                if (current.meta?.id != meta.id) current else current.copy(isCommentsLoadingMore = true)
            }

            try {
                val page = fetchCommentsPage(meta, page = nextPage)

                _uiState.update { current ->
                    if (current.meta?.id != meta.id) {
                        current
                    } else {
                        val appended = page.items.filterNot { fetched ->
                            current.comments.any { existing -> existing.id == fetched.id }
                        }
                        val updatedComments = current.comments + appended
                        val shouldAdvanceSelection =
                            selectNextAfterLoad &&
                                current.selectedComment?.id == selectedCommentId &&
                                current.selectedComment?.id == currentLastCommentId &&
                                appended.isNotEmpty()

                        current.copy(
                            comments = updatedComments,
                            commentsCurrentPage = maxOf(current.commentsCurrentPage, page.currentPage),
                            commentsPageCount = maxOf(current.commentsPageCount, page.pageCount),
                            isCommentsLoadingMore = false,
                            commentsError = null,
                            selectedComment = if (shouldAdvanceSelection) appended.first() else current.selectedComment
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to load more Trakt comments for ${meta.id}: ${error.message}")
                _uiState.update { current ->
                    if (current.meta?.id != meta.id) {
                        current
                    } else {
                        current.copy(
                            isCommentsLoadingMore = false,
                            commentsPageCount = current.commentsCurrentPage
                        )
                    }
                }
            }
        }
    }

    private fun openCommentOverlay(review: TraktCommentReview) {
        _uiState.update { state ->
            state.copy(selectedComment = review)
        }
    }

    private fun advanceCommentOverlay(direction: Int) {
        if (direction == 0) return
        val state = _uiState.value
        val selected = state.selectedComment ?: return
        val selectedIndex = state.comments.indexOfFirst { it.id == selected.id }
        if (selectedIndex < 0) return

        val targetIndex = selectedIndex + direction
        if (targetIndex in state.comments.indices) {
            _uiState.update { current ->
                if (current.selectedComment?.id != selected.id) {
                    current
                } else {
                    current.copy(selectedComment = current.comments.getOrNull(targetIndex) ?: current.selectedComment)
                }
            }
            return
        }

        if (direction > 0) {
            loadMoreComments(selectNextAfterLoad = true)
        }
    }

    private fun dismissCommentOverlay() {
        _uiState.update { state ->
            state.copy(selectedComment = null)
        }
    }

    private fun cancelCommentsRequests() {
        commentsJob?.cancel()
        commentsLoadMoreJob?.cancel()
    }

    private fun loadWeTrakrRatingAsync(meta: Meta) {
        weTrakrRatingJob?.cancel()
        weTrakrRatingJob = viewModelScope.launch {
            val rating = if (weTrakrConnected && supportsComments(meta) && traktSettingsDataStore.showWeTrakrRating.first()) {
                runCatching { weTrakrCatalogService.getRating(meta, itemId, itemType) }
                    .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrNull()
            } else {
                null
            }
            _uiState.update { current ->
                if (current.meta?.id != meta.id) current else current.copy(weTrakrRating = rating?.toFloat())
            }
        }
    }

    private fun loadMoreLikeThisAsync(meta: Meta) {
        moreLikeThisJob?.cancel()
        moreLikeThisJob = viewModelScope.launch {
            val source = when {
                shouldLoadWeTrakrMoreLikeThis(meta) -> MoreLikeThisSource.WETRAKR
                shouldLoadSimklMoreLikeThis() -> MoreLikeThisSource.SIMKL
                shouldLoadTraktMoreLikeThis(meta) -> MoreLikeThisSource.TRAKT
                else -> {
                    val settings = tmdbSettingsDataStore.settings.first()
                    if (!shouldLoadMoreLikeThis(settings)) {
                        _uiState.update { it.copy(moreLikeThis = emptyList(), moreLikeThisSource = null) }
                        return@launch
                    }
                    MoreLikeThisSource.TMDB
                }
            }

            val rawRecommendations = when (source) {
                MoreLikeThisSource.TRAKT -> {
                    runCatching {
                        traktRelatedService.getRelated(
                            meta = meta,
                            fallbackItemId = itemId,
                            fallbackItemType = itemType
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load Trakt related titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.SIMKL -> {
                    runCatching {
                        simklRelatedService.getRelated(
                            meta = meta,
                            fallbackItemId = itemId,
                            fallbackItemType = itemType
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load Simkl related titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.WETRAKR -> {
                    runCatching {
                        weTrakrCatalogService.getSimilar(
                            meta = meta,
                            fallbackItemId = itemId,
                            fallbackItemType = itemType
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load WeTrakr similar titles for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }

                MoreLikeThisSource.TMDB -> {
                    val settings = tmdbSettingsDataStore.settings.first()
                    val tmdbContentType = resolveTmdbContentType(meta)
                    val tmdbLookupType = tmdbContentType.toApiString()
                    val tmdbId = tmdbService.ensureTmdbId(meta.id, tmdbLookupType, fallbackImdbId = meta.imdbId)
                        ?: tmdbService.ensureTmdbId(itemId, itemType, fallbackImdbId = meta.imdbId)
                    if (tmdbId.isNullOrBlank()) {
                        _uiState.update { it.copy(moreLikeThis = emptyList(), moreLikeThisSource = null) }
                        return@launch
                    }

                    runCatching {
                        tmdbMetadataService.fetchMoreLikeThis(
                            tmdbId = tmdbId,
                            contentType = tmdbContentType,
                            language = settings.language
                        )
                    }.getOrElse {
                        Log.w(TAG, "Failed to load More like this for ${meta.id}: ${it.message}")
                        emptyList()
                    }
                }
            }

            val pattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
            val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
            val recommendations = if (hideUnreleasedContent) {
                val today = LocalDate.now()
                rawRecommendations.filterNot { it.isUnreleased(today) }
            } else {
                rawRecommendations
            }.withCustomPosterUrls(
                com.nuvio.tv.core.poster.patternForScreen(pattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, enabledScreens)
            )

            _uiState.update { state ->
                if (state.meta == null || state.meta.id == meta.id) {
                    state.copy(
                        moreLikeThis = recommendations,
                        moreLikeThisSource = source.takeIf { recommendations.isNotEmpty() }
                    )
                } else {
                    state
                }
            }
        }
    }

    private fun shouldLoadMoreLikeThis(settings: TmdbSettings): Boolean {
        return settings.enabled && settings.useMoreLikeThis
    }

    private fun shouldLoadTraktMoreLikeThis(meta: Meta): Boolean {
        if (!traktAuthenticated) return false
        if (moreLikeThisSourcePreference != com.nuvio.tv.data.local.MoreLikeThisSourcePreference.TRAKT) return false
        return when (meta.type) {
            ContentType.MOVIE -> true
            ContentType.SERIES, ContentType.TV -> true
            else -> meta.apiType in listOf("movie", "series", "tv", "show")
        }
    }

    private fun shouldLoadWeTrakrMoreLikeThis(meta: Meta): Boolean {
        if (moreLikeThisSourcePreference != com.nuvio.tv.data.local.MoreLikeThisSourcePreference.WETRAKR) return false
        return weTrakrConnected && supportsComments(meta)
    }

    private fun shouldLoadSimklMoreLikeThis(): Boolean {
        if (moreLikeThisSourcePreference != com.nuvio.tv.data.local.MoreLikeThisSourcePreference.SIMKL) return false
        return simklAuthRepository.state.value.isAuthenticated
    }

    private fun loadCollectionAsync(collectionId: Int, collectionName: String?, settings: TmdbSettings) {
        collectionJob?.cancel()
        collectionJob = viewModelScope.launch {
            if (!settings.enabled || !settings.useCollections) {
                _uiState.update { it.copy(collection = emptyList(), collectionName = null) }
                return@launch
            }

            val collection = runCatching {
                tmdbMetadataService.fetchMovieCollection(
                    collectionId = collectionId,
                    language = settings.language
                )
            }.getOrElse {
                Log.w(TAG, "Failed to load collection $collectionId: ${it.message}")
                TmdbMovieCollection(name = null, items = emptyList())
            }

            val collectionPattern = layoutPreferenceDataStore.customPosterUrlPattern.first()
            val collectionEnabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()
            val filteredItems = if (hideUnreleasedContent) {
                val today = LocalDate.now()
                collection.items.filterNot { it.isUnreleased(today) }
            } else {
                collection.items
            }.withCustomPosterUrls(
                com.nuvio.tv.core.poster.patternForScreen(collectionPattern, com.nuvio.tv.core.poster.CustomPosterScreen.DETAILS, collectionEnabledScreens)
            )

            _uiState.update { state ->
                state.copy(
                    collection = filteredItems,
                    collectionName = collection.name ?: collectionName
                )
            }
        }
    }

    private fun cachedMdbListRatings(meta: Meta): CachedMdbListRatings? {
        val settings = mdbListSettingsAtLoad ?: return null
        val result = mdbListRepository.cachedRatingsForMeta(
            meta = meta,
            fallbackItemId = itemId,
            fallbackItemType = itemType,
            settings = settings
        ) ?: return null
        return CachedMdbListRatings(result.ratings, settings.enabledRatingOrder())
    }

    private class CachedMdbListRatings(val ratings: MDBListRatings, val order: List<String>)

    private suspend fun loadMDBListRatings(meta: Meta) {
        val settings = mdbListSettingsDataStore.settings.first()
        val isMdbListActive = mdbListRepository.isAvailable(settings)
        val ratingsResult = runCatching {
            mdbListRepository.getRatingsForMeta(
                meta = meta,
                fallbackItemId = itemId,
                fallbackItemType = itemType
            )
        }.getOrNull()

        _uiState.update { state ->
            state.copy(
                mdbListRatings = ratingsResult?.ratings,
                mdbListRatingOrder = settings.enabledRatingOrder(),
                isMdbListRatingsActive = isMdbListActive
            )
        }
    }

    private fun loadEpisodeRatingsAsync(meta: Meta) {
        episodeRatingsJob?.cancel()

        val isSeries = meta.type == ContentType.SERIES || meta.type == ContentType.TV || isSeriesLikeType(meta.apiType)
        if (!isSeries) {
            _uiState.update {
                it.copy(
                    episodeImdbRatings = emptyMap(),
                    isEpisodeRatingsLoading = false,
                    episodeRatingsError = null
                )
            }
            return
        }

        episodeRatingsJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    episodeImdbRatings = emptyMap(),
                    isEpisodeRatingsLoading = true,
                    episodeRatingsError = null
                )
            }

            // Ratings the addon supplied on meta.videos[].rating. The repository below
            // still wins wherever it has an entry.
            val addonRatings: Map<Pair<Int, Int>, Double> = meta.videos.mapNotNull { video ->
                val season = video.season ?: return@mapNotNull null
                val episode = video.episode ?: return@mapNotNull null
                val rating = video.rating ?: return@mapNotNull null
                (season to episode) to rating
            }.toMap()

            try {
                val tmdbContentType = resolveTmdbContentType(meta)
                if (tmdbContentType !in listOf(ContentType.SERIES, ContentType.TV)) {
                    _uiState.update {
                        it.copy(
                            episodeImdbRatings = addonRatings,
                            isEpisodeRatingsLoading = false,
                            episodeRatingsError = null
                        )
                    }
                    return@launch
                }

                val tmdbLookupType = tmdbContentType.toApiString()
                val tmdbIdString = tmdbService.ensureTmdbId(meta.id, tmdbLookupType, fallbackImdbId = meta.imdbId)
                    ?: tmdbService.ensureTmdbId(itemId, itemType, fallbackImdbId = meta.imdbId)
                val tmdbId = tmdbIdString?.toIntOrNull()
                val imdbId = extractImdbId(meta.id) ?: extractImdbId(itemId) ?: meta.imdbId

                if (tmdbId == null && imdbId == null) {
                    _uiState.update { state ->
                        if (state.meta == null || state.meta.id != meta.id) {
                            state
                        } else {
                            state.copy(
                                episodeImdbRatings = addonRatings,
                                isEpisodeRatingsLoading = false,
                                episodeRatingsError = if (addonRatings.isEmpty()) {
                                    localizedContext.getString(R.string.ratings_unavailable)
                                } else {
                                    null
                                }
                            )
                        }
                    }
                    return@launch
                }

                val ratings = imdbEpisodeRatingsRepository.getEpisodeRatings(
                    imdbId = imdbId,
                    tmdbId = tmdbId,
                    addonEpisodes = meta.videos.map { AddonEpisodeAirDate(it.season, it.episode, it.released) }
                )

                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            episodeImdbRatings = addonRatings + ratings,
                            isEpisodeRatingsLoading = false,
                            episodeRatingsError = null
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to load episode ratings for ${meta.id}: ${error.message}")
                _uiState.update { state ->
                    if (state.meta == null || state.meta.id != meta.id) {
                        state
                    } else {
                        state.copy(
                            episodeImdbRatings = addonRatings,
                            isEpisodeRatingsLoading = false,
                            episodeRatingsError = if (addonRatings.isEmpty()) {
                                localizedContext.getString(R.string.ratings_load_error)
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }

    private suspend fun enrichMeta(meta: Meta): Meta {
        val settings = tmdbSettingsDataStore.settings.first()
        if (!settings.enabled) return meta

        val tmdbContentType = resolveTmdbContentType(meta)
        val tmdbLookupType = tmdbContentType.toApiString()
        val tmdbId = tmdbService.ensureTmdbId(meta.id, tmdbLookupType, fallbackImdbId = meta.imdbId)
            ?: tmdbService.ensureTmdbId(itemId, itemType, fallbackImdbId = meta.imdbId)
            ?: return meta

        val isSeries = isSeriesLikeType(meta.apiType)
        val needsEpisodes = (settings.useEpisodes || settings.useSeasonPosters) && isSeries

        // Fetch main enrichment and episode enrichment in parallel.
        val (enrichment, episodeMap) = coroutineScope {
            val main = async(Dispatchers.IO) {
                tmdbMetadataService.fetchEnrichment(
                    tmdbId = tmdbId,
                    contentType = tmdbContentType,
                    language = settings.language
                )
            }
            val episodes = if (needsEpisodes) {
                async(Dispatchers.IO) {
                    val seasonNumbers = meta.videos.mapNotNull { it.season }.distinct()
                    tmdbMetadataService.fetchEpisodeEnrichment(
                        tmdbId = tmdbId,
                        seasonNumbers = seasonNumbers,
                        language = settings.language
                    )
                }
            } else null
            main.await() to episodes?.await()
        }

        var updated = meta

        if (enrichment != null && settings.useArtwork) {
            updated = updated.copy(
                background = enrichment.backdrop ?: updated.background,
                logo = enrichment.logo ?: updated.logo
            )
        }

        if (enrichment != null && settings.useBasicInfo) {
            updated = updated.copy(
                name = enrichment.localizedTitle ?: updated.name,
                description = enrichment.description ?: updated.description
            )
            if (enrichment.genres.isNotEmpty()) {
                updated = updated.copy(genres = enrichment.genres)
            }
        }

        // Store TMDB rating separately so it can be shown with its own icon on the details screen.
        if (enrichment?.rating != null && settings.useBasicInfo) {
            _uiState.update { it.copy(tmdbRating = enrichment.rating.toFloat()) }
        }

        if (enrichment != null && settings.useDetails) {
            updated = updated.copy(
                runtime = enrichment.runtimeMinutes?.toString() ?: updated.runtime,
                status = enrichment.status ?: updated.status,
                ageRating = enrichment.ageRating ?: updated.ageRating,
                country = enrichment.countries?.joinToString(", ") ?: updated.country,
                language = enrichment.language ?: updated.language
            )
        }

        if (enrichment != null && settings.useCredits) {
            val peopleCredits = buildList {
                addAll(enrichment.directorMembers)
                addAll(enrichment.writerMembers)
                addAll(enrichment.castMembers)
            }
                .filter { it.name.isNotBlank() }
                .distinctBy { it.tmdbId ?: (it.name.lowercase() + "|" + (it.character ?: "")) }

            if (peopleCredits.isNotEmpty()) {
                updated = updated.copy(
                    castMembers = peopleCredits,
                    cast = enrichment.castMembers.takeIf { it.isNotEmpty() }?.map { it.name } ?: updated.cast
                )
            }
            updated = updated.copy(
                director = if (enrichment.director.isNotEmpty()) enrichment.director else updated.director,
                writer = if (enrichment.writer.isNotEmpty()) enrichment.writer else updated.writer
            )
        }

        if (enrichment != null && settings.useProductions && enrichment.productionCompanies.isNotEmpty()) {
            updated = updated.copy(productionCompanies = enrichment.productionCompanies)
        }

        if (enrichment != null && settings.useNetworks && enrichment.networks.isNotEmpty()) {
            updated = updated.copy(networks = enrichment.networks)
        }

        if (enrichment != null && settings.useTrailers && enrichment.trailers.isNotEmpty()) {
            val mergedTrailers = mergeTrailers(
                existing = updated.trailers,
                incoming = enrichment.trailers
            )
            if (mergedTrailers.isNotEmpty()) {
                updated = updated.copy(
                    trailers = mergedTrailers,
                    trailerYtIds = mergedTrailers.mapNotNull { it.ytId }.distinct(),
                    trailerUrls = mergedTrailers.mapNotNull { it.url }.distinct()
                )
            }
        }

        if (!episodeMap.isNullOrEmpty()) {
            updated = updated.copy(
                videos = meta.videos.map { video ->
                    val key = if (video.season != null && video.episode != null) video.season to video.episode else null
                    val ep = key?.let { episodeMap[it] }
                    video.copy(
                        title = if (settings.useEpisodes) ep?.title ?: video.title else video.title,
                        overview = if (settings.useEpisodes) ep?.overview ?: video.overview else video.overview,
                        released = selectEpisodeReleaseValue(
                            addonReleased = video.released,
                            tmdbAirDate = ep?.airDate,
                            useTmdbReleaseDates = false
                        ),
                        thumbnail = if (settings.useEpisodes) ep?.thumbnail ?: video.thumbnail else video.thumbnail,
                        runtime = if (settings.useEpisodes) ep?.runtimeMinutes ?: video.runtime else video.runtime,
                        seasonPoster = if (settings.useSeasonPosters) ep?.seasonPoster ?: video.seasonPoster else video.seasonPoster
                    )
                }
            )
        }

        if (enrichment?.collectionId != null) {
            loadCollectionAsync(enrichment.collectionId, enrichment.collectionName, settings)
        }

        return updated
    }

    private fun resolveTmdbContentType(meta: Meta): ContentType {
        val fromRoute = parseApiTypeToContentType(itemType)
        if (fromRoute != null) return fromRoute

        val fromMetaApi = parseApiTypeToContentType(meta.apiType)
        if (fromMetaApi != null) return fromMetaApi

        return when (meta.type) {
            ContentType.SERIES, ContentType.TV -> ContentType.SERIES
            ContentType.MOVIE -> ContentType.MOVIE
            else -> ContentType.MOVIE
        }
    }

    private fun parseApiTypeToContentType(apiType: String?): ContentType? {
        val normalized = apiType?.trim()?.lowercase().orEmpty()
        return when (normalized) {
            "movie", "film" -> ContentType.MOVIE
            "series", "tv", "show", "tvshow", "anime" -> ContentType.SERIES
            else -> null
        }
    }

    internal fun selectEntryEpisodeSeason(season: Int) {
        selectSeason(season, SeasonSelectionMode.ENTRY_EPISODE)
    }

    private fun selectSeason(season: Int, mode: SeasonSelectionMode = SeasonSelectionMode.MANUAL) {
        val meta = _uiState.value.meta ?: return
        seasonSelectionMode = mode
        val episodes = getEpisodesForSeason(meta, season)
        _uiState.update {
            it.copy(
                selectedSeason = season,
                episodesForSeason = episodes
            )
        }
    }

    private fun getEpisodesForSeason(meta: Meta, season: Int): List<Video> {
        val videos = meta.videos
        if (meta.apiType.equals("tv", ignoreCase = true)) {
            // Match Mobile's groupedEpisodesForDisplay: ignore unnumbered EPG
            // rows and group videos without a season under specials (season 0).
            return videos
                .filter { it.season != null || it.episode != null }
                .filter { (it.season ?: 0) == season }
                .map { if (it.season == null) it.copy(season = 0) else it }
                .sortedBy { it.episode }
        }
        val filtered = videos.filter { it.season == season }
        if (filtered.isNotEmpty()) return filtered.sortedBy { it.episode }
        // Fallback: if no videos match the season (e.g. "other" type with
        // null seasons), return all videos with synthetic season/episode
        // numbers so the episode UI can track watched state.
        if (videos.isNotEmpty() && videos.all { it.season == null }) {
            return videos.mapIndexed { index, video ->
                video.copy(season = 1, episode = index + 1)
            }
        }
        return emptyList()
    }

    private fun selectCommentsMode(mode: CommentsMode) {
        val meta = _uiState.value.meta ?: return
        if (_uiState.value.commentsMode == mode) return
        val nextTarget = resolveCommentsEpisodeTarget(
            meta = meta,
            preferredSeason = _uiState.value.selectedSeason,
            existingTarget = _uiState.value.commentsEpisodeTarget
        )
        _uiState.update {
            it.copy(
                commentsMode = mode,
                commentsEpisodeTarget = nextTarget,
                selectedComment = null
            )
        }
        if (commentsSource != null && supportsComments(meta)) {
            loadComments(meta, forceRefresh = true)
        }
    }

    private fun selectCommentsEpisode(video: Video) {
        val meta = _uiState.value.meta ?: return
        if (_uiState.value.commentsEpisodeTarget?.id == video.id && _uiState.value.commentsMode == CommentsMode.EPISODE) {
            return
        }
        _uiState.update {
            it.copy(
                commentsMode = CommentsMode.EPISODE,
                commentsEpisodeTarget = video,
                selectedComment = null
            )
        }
        if (commentsSource != null && supportsComments(meta)) {
            loadComments(meta, forceRefresh = true)
        }
    }

    private fun currentCommentsEpisodeTarget(meta: Meta): Video? {
        val state = _uiState.value
        if (state.commentsMode != CommentsMode.EPISODE) return null
        return resolveCommentsEpisodeTarget(
            meta = meta,
            preferredSeason = state.selectedSeason,
            existingTarget = state.commentsEpisodeTarget
        )
    }

    private fun resolveCommentsEpisodeTarget(
        meta: Meta,
        preferredSeason: Int,
        existingTarget: Video?
    ): Video? {
        val allEpisodes = meta.videos.filter { it.season != null && it.episode != null }
        if (allEpisodes.isEmpty()) return null

        existingTarget
            ?.takeIf { target ->
                allEpisodes.any { episode ->
                    episode.season == target.season && episode.episode == target.episode
                }
            }
            ?.let { return it }

        val nextToWatch = _uiState.value.nextToWatch
        nextToWatch?.nextVideoId
            ?.let { nextVideoId ->
                allEpisodes.firstOrNull { episode -> episode.id == nextVideoId }
            }
            ?.let { return it }

        nextToWatch
            ?.takeIf { it.nextSeason != null && it.nextEpisode != null }
            ?.let { target ->
                allEpisodes.firstOrNull { episode ->
                    episode.season == target.nextSeason && episode.episode == target.nextEpisode
                }
            }
            ?.let { return it }

        return allEpisodes.firstOrNull { it.season == preferredSeason }
            ?: allEpisodes.firstOrNull { (it.season ?: 0) > 0 }
            ?: allEpisodes.first()
    }

    private fun reevaluateSeriesWatchedBadge() {
        val badge = currentSeriesWatchedBadge() ?: return
        // The saved badge ids change once the profile is resolved and its ids are loaded, from the
        // episodes as they are then; a newer call replaces this one.
        seriesBadgeSync.sync(::currentSeriesWatchedBadge)
        _uiState.update { state ->
            if (state.isMovieWatched == badge.allWatched) state else state.copy(isMovieWatched = badge.allWatched)
        }
    }

    /** The series' badge from the episodes Details shows now, or null when it is not a series with episodes. */
    private fun currentSeriesWatchedBadge(): SeriesWatchedBadge? {
        val contentId = _effectiveContentId.value
        val meta = _uiState.value.meta ?: return null
        if (!isSeriesLikeType(meta.apiType)) return null

        val episodes = meta.watchableEpisodes()
        if (episodes.isEmpty()) return null

        val watchedEpisodes = _uiState.value.watchedEpisodes
        val progressMap = _uiState.value.episodeProgressMap

        val allWatched = episodes.all { video ->
            val key = video.season!! to video.episode!!
            key in watchedEpisodes || progressMap[key]?.isCompleted() == true
        }

        val allIds = buildSet {
            add(contentId)
            meta.id.takeIf { it.isNotBlank() && it != contentId }?.let { add(it) }
            itemId.takeIf { it.isNotBlank() && it != contentId }?.let { add(it) }
        }
        // Both inputs must come from one profile; until both have been read, the badge belongs to none.
        val episodesProfileId = watchedEpisodesProfileId?.takeIf { it == episodeProgressProfileId }
        return SeriesWatchedBadge(allIds, allWatched, episodesProfileId)
    }

    private fun calculateNextToWatch() {
        refreshRewatchEpisodes()
        val meta = _uiState.value.meta ?: return
        val progressMap = _uiState.value.episodeProgressMap
        val watchedEpisodes = _uiState.value.watchedEpisodes
        val isSeries = isSeriesLikeType(meta.apiType)

        // Don't override an existing nextToWatch with a computation from empty progress data.
        // The inline computation in applyMetaWithEnrichment reads directly from the repo
        // and may have better data than the UI state observer at this point.
        if (isSeries && progressMap.isEmpty() && watchedEpisodes.isEmpty() && _uiState.value.nextToWatch != null) {
            return
        }

        nextToWatchJob?.cancel()

        nextToWatchJob = viewModelScope.launch {
            val nextToWatch = computeNextToWatch(meta, progressMap, watchedEpisodes)
            updateNextToWatch(nextToWatch)
        }
    }

    /**
     * The last completed canonical mark, by time, or null when there is none.
     *
     * A mark inside the run and a mark past it both carry the time of the viewing, so the newest mark
     * is what tells the run where the user is now. The local watched items cover batch marks that
     * have not reached the progress map yet, and the progress map covers playback marks.
     */
    private suspend fun latestCompletedCanonicalMark(
        progressMap: Map<Pair<Int, Int>, WatchProgress>,
    ): Triple<Int, Int, Long>? {
        val marks = buildMap<Pair<Int, Int>, Long> {
            watchedItemsPreferences.getWatchedEpisodesWithTimestamps(_effectiveContentId.value)
                .first()
                .forEach { (position, watchedAt) -> put(position, watchedAt) }
            progressMap.values.forEach { progress ->
                val season = progress.season ?: return@forEach
                val episode = progress.episode ?: return@forEach
                if (!progress.isCompleted()) return@forEach
                val position = season to episode
                put(position, maxOf(get(position) ?: 0L, progress.lastWatched))
            }
        }
        val latest = marks.maxByOrNull { (_, watchedAt) -> watchedAt } ?: return null
        return Triple(latest.key.first, latest.key.second, latest.value)
    }

    private suspend fun computeNextToWatch(
        meta: Meta,
        progressMap: Map<Pair<Int, Int>, WatchProgress> = emptyMap(),
        watchedEpisodes: Set<Pair<Int, Int>> = emptySet()
    ): NextToWatch {
        val isSeries = isSeriesLikeType(meta.apiType)

        if (!isSeries) {
            val progress = watchProgressRepository.getProgress(_effectiveContentId.value).first()
            return if (progress != null && shouldResumeProgress(progress)) {
                NextToWatch(
                    watchProgress = progress,
                    isResume = true,
                    nextVideoId = meta.id,
                    nextSeason = null,
                    nextEpisode = null,
                    displayText = localizedContext.getString(R.string.detail_btn_resume)
                )
            } else {
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = meta.id,
                    nextSeason = null,
                    nextEpisode = null,
                    displayText = localizedContext.getString(R.string.detail_btn_play)
                )
            }
        }

        val allEpisodes = meta.videos
            .filter { it.season != null && it.episode != null }
            .filter { it.available != false }
            .sortedWith(compareBy({ it.season }, { it.episode }))

        if (allEpisodes.isEmpty()) {
            return NextToWatch(
                watchProgress = null,
                isResume = false,
                nextVideoId = meta.id,
                nextSeason = null,
                nextEpisode = null,
                displayText = localizedContext.getString(R.string.detail_btn_play)
            )
        }

        val nonSpecialEpisodes = allEpisodes.filter { (it.season ?: 0) > 0 }
        val episodePool = if (nonSpecialEpisodes.isNotEmpty()) nonSpecialEpisodes else allEpisodes

        // A rewatch run the user is following decides where Play goes while the canonical watch has
        // not moved past the run's next step. A local mark of that step is part of the run and moves
        // it forward, while an episode the user watched further after the run retires it. When the
        // run has no episode after it, or the account holds no run for this series, the canonical
        // position decides exactly as it does without a run.
        val rewatchRun = rewatchRunFor(meta.id) ?: rewatchRunFor(_effectiveContentId.value)
        if (rewatchRun != null) {
            val showUnairedNextUp = layoutPreferenceDataStore.showUnairedNextUp.first()
            val expectedNext = nextEpisodeAfterRun(
                episodes = episodePool,
                run = rewatchRun,
                showUnairedNextUp = showUnairedNextUp,
            )
            val latestMark = latestCompletedCanonicalMark(progressMap)
            val action = rewatchRun.playActionFor(
                expectedNextSeason = expectedNext?.season,
                expectedNextEpisode = expectedNext?.episode,
                latestMarkSeason = latestMark?.first,
                latestMarkEpisode = latestMark?.second,
                latestMarkedAtEpochMs = latestMark?.third ?: 0L,
            )
            val runEpisode = when (action) {
                RewatchPlayAction.KEEP -> expectedNext
                RewatchPlayAction.ADVANCE -> expectedNext?.let { next ->
                    val advancedRun = rewatchRun.copy(
                        seasonNumber = next.season ?: rewatchRun.seasonNumber,
                        episodeNumber = next.episode ?: rewatchRun.episodeNumber,
                        markedAtEpochMs = latestMark?.third ?: rewatchRun.markedAtEpochMs,
                    )
                    nextEpisodeAfterRun(episodePool, advancedRun, showUnairedNextUp)
                }
                RewatchPlayAction.REJECT -> null
            }
            if (runEpisode != null) {
                // Starting the run's next episode does not throw away the position the user already
                // reached in it: the player resumes from there, and the button says so.
                val runProgress = runEpisode.season?.let { season ->
                    runEpisode.episode?.let { episode -> progressMap[season to episode] }
                }?.takeIf { progress -> shouldResumeProgress(progress) }
                return NextToWatch(
                    watchProgress = runProgress,
                    isResume = runProgress != null,
                    nextVideoId = runEpisode.id,
                    nextSeason = runEpisode.season,
                    nextEpisode = runEpisode.episode,
                    displayText = if (runProgress != null) {
                        localizedContext.getString(
                            R.string.detail_btn_resume_episode,
                            runEpisode.season,
                            runEpisode.episode
                        )
                    } else {
                        localizedContext.getString(
                            R.string.detail_btn_next_episode,
                            runEpisode.season,
                            runEpisode.episode
                        )
                    }
                )
            }
        }

        val useFurthestEpisode = layoutPreferenceDataStore.nextUpFromFurthestEpisode.first()
        val latestSeriesProgress = if (useFurthestEpisode) {
            // When using furthest episode mode, consider both progressMap entries
            // AND watchedEpisodes (batch marks) to find the furthest watched episode.
            val furthestFromProgress = progressMap.values
                .filter { it.isCompleted() || shouldResumeProgress(it) }
                .maxWithOrNull(
                    compareBy<WatchProgress> { it.season ?: 0 }
                        .thenBy { it.episode ?: 0 }
                )
            val furthestFromWatched = watchedEpisodes
                .maxWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
                ?.let { (s, e) ->
                    // Only use watchedEpisodes entry if it's further than progressMap
                    val progressFurthest = furthestFromProgress?.let { (it.season ?: 0) to (it.episode ?: 0) }
                    if (progressFurthest == null || s > progressFurthest.first || (s == progressFurthest.first && e > progressFurthest.second)) {
                        episodePool.firstOrNull { it.season == s && it.episode == e }?.let { video ->
                            WatchProgress(
                                contentId = _effectiveContentId.value,
                                contentType = "series",
                                name = "",
                                poster = null, backdrop = null, logo = null,
                                videoId = video.id,
                                season = video.season,
                                episode = video.episode,
                                episodeTitle = video.title,
                                position = 1L, duration = 1L,
                                lastWatched = System.currentTimeMillis(),
                                progressPercent = 100f
                            )
                        }
                    } else null
                }
            furthestFromWatched ?: furthestFromProgress
        } else {
            progressMap.values
                .sortedWith(
                    compareByDescending<WatchProgress> { it.lastWatched }
                        .thenByDescending { it.season ?: 0 }
                        .thenByDescending { it.episode ?: 0 }
                )
                .firstOrNull()
        }
        val effectiveLatestProgress = latestSeriesProgress ?: run {
            if (watchedEpisodes.isEmpty()) null
            else {
                val watchedWithTimestamps = watchedItemsPreferences
                    .getWatchedEpisodesWithTimestamps(_effectiveContentId.value)
                    .first()
                val highest = watchedWithTimestamps.entries
                    .maxWithOrNull(compareBy<Map.Entry<Pair<Int, Int>, Long>> { it.value }
                        .thenBy { it.key.first }
                        .thenBy { it.key.second })
                highest?.let { (key, watchedAt) ->
                    val (s, e) = key
                    episodePool.firstOrNull { it.season == s && it.episode == e }?.let { video ->
                        WatchProgress(
                            contentId = _effectiveContentId.value,
                            contentType = "series",
                            name = "",
                            poster = null, backdrop = null, logo = null,
                            videoId = video.id,
                            season = video.season,
                            episode = video.episode,
                            episodeTitle = video.title,
                            position = 1L, duration = 1L,
                            lastWatched = watchedAt,
                            progressPercent = 100f
                        )
                    }
                }
            }
        }
        val defaultEpisode = findPreferredDefaultEpisode(meta)?.takeIf { preferred ->
            episodePool.any { it.id == preferred.id }
        }

        return buildNextToWatchFromLatestProgress(
            latestProgress = effectiveLatestProgress,
            episodes = episodePool,
            fallbackProgressMap = progressMap,
            watchedEpisodes = watchedEpisodes,
            metaId = meta.id,
            defaultEpisode = defaultEpisode,
            isRewatchMode = !useFurthestEpisode
        )
    }

    private fun buildNextToWatchFromLatestProgress(
        latestProgress: WatchProgress?,
        episodes: List<Video>,
        fallbackProgressMap: Map<Pair<Int, Int>, WatchProgress>,
        watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
        metaId: String,
        defaultEpisode: Video? = null,
        isRewatchMode: Boolean = false
    ): NextToWatch {
        if (episodes.isEmpty()) {
            return NextToWatch(
                watchProgress = null,
                isResume = false,
                nextVideoId = metaId,
                nextSeason = null,
                nextEpisode = null,
                displayText = localizedContext.getString(R.string.detail_btn_play)
            )
        }

        val anchoredProgress = resolveNextToWatchLatestProgress(
            latestProgress = latestProgress,
            progressEntries = fallbackProgressMap.values,
            isResumable = ::shouldResumeProgress,
            nextUpFromFurthestEpisode = !isRewatchMode
        )

        if (anchoredProgress?.season != null && anchoredProgress.episode != null) {
            val season = anchoredProgress.season
            val episode = anchoredProgress.episode
            val matchedIndex = episodes.indexOfFirst { it.season == season && it.episode == episode }

            if (shouldResumeProgress(anchoredProgress)) {
                val matchedEpisode = if (matchedIndex >= 0) episodes[matchedIndex] else null
                return NextToWatch(
                    watchProgress = anchoredProgress,
                    isResume = true,
                    nextVideoId = matchedEpisode?.id ?: anchoredProgress.videoId,
                    nextSeason = season,
                    nextEpisode = episode,
                    displayText = localizedContext.getString(R.string.detail_btn_resume_episode, season, episode)
                )
            }

            if (anchoredProgress.isCompleted() && matchedIndex >= 0) {
                if (isRewatchMode) {
                    // In rewatch mode, simply take the next episode regardless of watched state
                    val next = episodes.getOrNull(matchedIndex + 1)
                    if (next != null) {
                        return NextToWatch(
                            watchProgress = null,
                            isResume = false,
                            nextVideoId = next.id,
                            nextSeason = next.season,
                            nextEpisode = next.episode,
                            displayText = localizedContext.getString(R.string.detail_btn_next_episode, next.season, next.episode)
                        )
                    }
                } else {
                    // Normal mode: skip already watched episodes
                    val nextUnwatched = episodes.subList(matchedIndex + 1, episodes.size)
                        .firstOrNull { candidate ->
                            val s = candidate.season ?: return@firstOrNull true
                            val e = candidate.episode ?: return@firstOrNull true
                            val progress = fallbackProgressMap[s to e]
                            val isWatched = progress?.isCompleted() == true || (s to e) in watchedEpisodes
                            !isWatched
                        }
                    if (nextUnwatched != null) {
                        return NextToWatch(
                            watchProgress = null,
                            isResume = false,
                            nextVideoId = nextUnwatched.id,
                            nextSeason = nextUnwatched.season,
                            nextEpisode = nextUnwatched.episode,
                            displayText = localizedContext.getString(R.string.detail_btn_next_episode, nextUnwatched.season, nextUnwatched.episode)
                        )
                    }
                }
            }
        }

        var resumeEpisode: Video? = null
        var resumeProgress: WatchProgress? = null
        var nextUnwatchedEpisode: Video? = null

        for (episode in episodes) {
            val season = episode.season ?: continue
            val ep = episode.episode ?: continue
            val progress = fallbackProgressMap[season to ep]

            if (progress != null) {
                if (shouldResumeProgress(progress)) {
                    resumeEpisode = episode
                    resumeProgress = progress
                    break
                } else if (progress.isCompleted()) {
                    continue
                }
            }
            // Check watchedEpisodes — covers both batch marks and episodes
            // that haven't propagated to episodeProgressMap yet.
            if (progress == null && (season to ep) in watchedEpisodes) {
                continue
            }
            if (progress == null) {
                if (nextUnwatchedEpisode == null) {
                    nextUnwatchedEpisode = episode
                }
                if (resumeEpisode == null) {
                    break
                }
            }
        }

        return when {
            resumeEpisode != null && resumeProgress != null -> {
                NextToWatch(
                    watchProgress = resumeProgress,
                    isResume = true,
                    nextVideoId = resumeEpisode.id,
                    nextSeason = resumeEpisode.season,
                    nextEpisode = resumeEpisode.episode,
                    displayText = localizedContext.getString(R.string.detail_btn_resume_episode, resumeEpisode.season, resumeEpisode.episode)
                )
            }
            nextUnwatchedEpisode != null -> {
                val hasWatchedSomething = fallbackProgressMap.isNotEmpty()
                val preferredEpisode = if (hasWatchedSomething) nextUnwatchedEpisode else (defaultEpisode ?: nextUnwatchedEpisode)
                val s = preferredEpisode.season
                val e = preferredEpisode.episode
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = preferredEpisode.id,
                    nextSeason = s,
                    nextEpisode = e,
                    displayText = if (hasWatchedSomething) {
                        localizedContext.getString(R.string.detail_btn_next_episode, s, e)
                    } else {
                        localizedContext.getString(R.string.detail_btn_play_episode, s, e)
                    }
                )
            }
            else -> {
                val firstEpisode = episodes.firstOrNull()
                NextToWatch(
                    watchProgress = null,
                    isResume = false,
                    nextVideoId = firstEpisode?.id ?: metaId,
                    nextSeason = firstEpisode?.season,
                    nextEpisode = firstEpisode?.episode,
                    displayText = if (firstEpisode != null) {
                        localizedContext.getString(R.string.detail_btn_play_episode, firstEpisode.season, firstEpisode.episode)
                    } else {
                        localizedContext.getString(R.string.detail_btn_play)
                    }
                )
            }
        }
    }

    private fun findPreferredDefaultEpisode(meta: Meta): Video? {
        val defaultVideoId = meta.behaviorHints?.defaultVideoId ?: return null
        return meta.videos.firstOrNull { it.id == defaultVideoId && it.available != false }
    }

    // Same rule the player uses to resume, so Resume never restarts from 0
    private fun shouldResumeProgress(progress: WatchProgress): Boolean = progress.isInProgress()

    private fun toggleLibrary() {
        if (
            _uiState.value.defaultLibraryTogglePending ||
            _uiState.value.removalConfirmations.isNotEmpty()
        ) {
            return
        }
        val meta = _uiState.value.meta ?: return
        viewModelScope.launch {
            val input = meta.toLibraryEntryInput()
            val wasInWatchlist = _uiState.value.isInWatchlist
            val wasInLibrary = _uiState.value.isInLibrary
            _uiState.update { it.copy(defaultLibraryTogglePending = true) }
            runCatching {
                libraryRepository.toggleDefault(input)
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    pendingDefaultLibraryToggle = input
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                    return@onSuccess
                }
                pendingDefaultLibraryToggle = null
                _uiState.update { it.copy(defaultLibraryTogglePending = false) }
                showMessage(localizedContext.libraryToggleMessage(wasInLibrary || wasInWatchlist, result.addedStatus))
            }.onFailure { error ->
                pendingDefaultLibraryToggle = null
                _uiState.update { it.copy(defaultLibraryTogglePending = false) }
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_library_failed),
                    isError = true
                )
            }
        }
    }

    private fun openListPicker() {
        val state = _uiState.value
        val meta = state.meta ?: return
        if (state.showListPicker || state.pickerPending) return
        _uiState.update {
            it.copy(
                showListPicker = true,
                pickerMembership = mergeTrackingMembershipWithTabs(it.libraryListTabs, emptyMap()),
                pickerPending = true,
                pickerError = null
            )
        }
        listPickerLoadJob = viewModelScope.launch {
            runCatching {
                val snapshot = libraryRepository.getMembershipSnapshot(meta.toLibraryEntryInput())
                _uiState.update {
                    it.copy(
                        pickerMembership = mergeTrackingMembershipWithTabs(it.libraryListTabs, snapshot.listMembership),
                        pickerPending = false,
                        pickerError = null
                    )
                }
            }.onFailure { error ->
                ensureActive()
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        pickerError = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_load_lists_failed),
                        showListPicker = false
                    )
                }
                showMessage(error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_load_lists_failed), isError = true)
            }
        }
    }

    private fun togglePickerMembership(listKey: String) {
        _uiState.update { current ->
            val updatedMembership = toggleTrackingMembershipSelection(
                tabs = current.libraryListTabs,
                membership = current.pickerMembership,
                listKey = listKey,
                contentType = current.meta?.apiType
            ) ?: return@update current
            current.copy(
                pickerMembership = updatedMembership,
                pickerError = null
            )
        }
    }

    private fun savePickerMembership() {
        if (_uiState.value.pickerPending) return
        val meta = _uiState.value.meta ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(pickerPending = true, pickerError = null) }
            runCatching {
                libraryRepository.applyMembershipChanges(
                    item = meta.toLibraryEntryInput(),
                    changes = ListMembershipChanges(
                        desiredMembership = _uiState.value.pickerMembership
                    )
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    pendingDefaultLibraryToggle = null
                    _uiState.update {
                        it.copy(
                            pickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    completePickerSave()
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        pickerError = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed)
                    )
                }
                showMessage(error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed), isError = true)
            }
        }
    }

    private fun dismissListPicker() {
        listPickerLoadJob?.cancel()
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                showListPicker = false,
                pickerPending = false,
                pickerError = null,
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
    }

    private fun confirmPickerRemoval() {
        if (_uiState.value.pickerPending || _uiState.value.defaultLibraryTogglePending) return
        val meta = _uiState.value.meta ?: return
        val confirmations = _uiState.value.removalConfirmations
        if (confirmations.isEmpty()) return
        val defaultToggle = pendingDefaultLibraryToggle
        if (defaultToggle != null) {
            confirmDefaultLibraryRemoval(defaultToggle, confirmations)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(pickerPending = true) }
            runCatching {
                libraryRepository.applyMembershipChanges(
                    item = meta.toLibraryEntryInput(),
                    changes = ListMembershipChanges(_uiState.value.pickerMembership),
                    confirmedRemovalProviders = confirmations.mapTo(linkedSetOf(), TrackingMembershipRemovalConfirmation::providerId)
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    _uiState.update {
                        it.copy(
                            pickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    completePickerSave()
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        pickerPending = false,
                        removalConfirmations = emptyList(),
                        pickerError = error.message
                            ?: context.getString(com.nuvio.tv.R.string.detail_error_update_lists_failed)
                    )
                }
            }
        }
    }

    private fun confirmDefaultLibraryRemoval(
        input: LibraryEntryInput,
        confirmations: List<TrackingMembershipRemovalConfirmation>
    ) {
        viewModelScope.launch {
            _uiState.update { it.copy(defaultLibraryTogglePending = true) }
            runCatching {
                libraryRepository.toggleDefault(
                    item = input,
                    confirmedRemovalProviders = confirmations.mapTo(
                        linkedSetOf(),
                        TrackingMembershipRemovalConfirmation::providerId
                    )
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    pendingDefaultLibraryToggle = null
                    _uiState.update {
                        it.copy(
                            defaultLibraryTogglePending = false,
                            removalConfirmations = emptyList()
                        )
                    }
                    showMessage(localizedContext.getString(R.string.detail_removed_from_library))
                }
            }.onFailure { error ->
                pendingDefaultLibraryToggle = null
                _uiState.update {
                    it.copy(
                        defaultLibraryTogglePending = false,
                        removalConfirmations = emptyList()
                    )
                }
                showMessage(
                    message = error.message
                        ?: context.getString(com.nuvio.tv.R.string.detail_error_update_library_failed),
                    isError = true
                )
            }
        }
    }

    private fun cancelPickerRemoval() {
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
    }

    private fun completePickerSave() {
        pendingDefaultLibraryToggle = null
        _uiState.update {
            it.copy(
                pickerPending = false,
                showListPicker = false,
                pickerError = null,
                defaultLibraryTogglePending = false,
                removalConfirmations = emptyList()
            )
        }
        showMessage(localizedContext.getString(R.string.detail_lists_updated))
    }

    private fun toggleMovieWatched() {
        val meta = _uiState.value.meta ?: return
        if (_uiState.value.isMovieWatchedPending) return
        if (meta.isSeriesWithWatchableEpisodes()) {
            toggleSeriesWatched(meta)
            return
        }
        if (!meta.isWatchedAsOneItem()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isMovieWatchedPending = true) }
            runCatching {
                if (_uiState.value.isMovieWatched) {
                    watchProgressRepository.removeFromHistory(_effectiveContentId.value, videoId = resolveFallbackVideoId())
                    showMessage(localizedContext.getString(R.string.detail_movie_marked_unwatched))
                } else {
                    watchProgressRepository.markAsCompleted(buildCompletedMovieProgress(meta))
                    showMessage(localizedContext.getString(R.string.detail_movie_marked_watched))
                }
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_watched_failed),
                    isError = true
                )
            }
            _uiState.update { it.copy(isMovieWatchedPending = false) }
        }
    }

    private fun toggleSeriesWatched(meta: Meta) {
        val markWatched = !_uiState.value.isMovieWatched
        viewModelScope.launch {
            _uiState.update { it.copy(isMovieWatchedPending = true) }
            val targets = meta.watchableEpisodes().filter { video ->
                val key = video.season!! to video.episode!!
                val watched = _uiState.value.episodeProgressMap[key]?.isCompleted() == true ||
                    key in _uiState.value.watchedEpisodes
                watched != markWatched
            }
            val keys = targets.map { it.season!! to it.episode!! }.toSet()
            if (markWatched) {
                _optimisticUnmarks -= keys
                _optimisticMarks += keys
            } else {
                _optimisticMarks -= keys
                _optimisticUnmarks += keys
            }
            runCatching {
                if (targets.isEmpty()) return@runCatching
                if (markWatched) {
                    watchProgressRepository.markAsCompletedBatch(
                        targets.map { buildCompletedEpisodeProgress(meta, it) }
                    )
                } else {
                    watchProgressRepository.removeFromHistoryBatch(
                        contentId = _effectiveContentId.value,
                        videoId = resolveFallbackVideoId(),
                        episodes = targets.map { Triple(it.season!!, it.episode!!, it.id) }
                    )
                }
            }.onSuccess {
                showMessage(
                    localizedContext.getString(
                        if (markWatched) R.string.detail_movie_marked_watched else R.string.detail_movie_marked_unwatched
                    )
                )
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_watched_failed),
                    isError = true
                )
            }
            _uiState.update { it.copy(isMovieWatchedPending = false) }
            reevaluateSeriesWatchedBadge()
        }
    }

    private fun toggleEpisodeWatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val season = video.season ?: return
        val episode = video.episode ?: return
        val pendingKey = episodePendingKey(video)
        if (_uiState.value.episodeWatchedPendingKeys.contains(pendingKey)) return

        seasonSelectionMode = seasonSelectionMode.afterEpisodeWatchedChange()
        viewModelScope.launch {
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKey)
            }

            val isWatched = _uiState.value.episodeProgressMap[season to episode]?.isCompleted() == true
                || _uiState.value.watchedEpisodes.contains(season to episode)
            runCatching {
                if (isWatched) {
                    _optimisticMarks -= season to episode
                    _optimisticUnmarks += season to episode
                    watchProgressRepository.removeFromHistory(_effectiveContentId.value, videoId = video.id, season = season, episode = episode)
                    showMessage(localizedContext.getString(R.string.detail_episode_marked_unwatched))
                } else {
                    _optimisticUnmarks -= season to episode
                    _optimisticMarks += season to episode
                    watchProgressRepository.markAsCompleted(buildCompletedEpisodeProgress(meta, video))
                    showMessage(localizedContext.getString(R.string.detail_episode_marked_watched))
                }
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_episode_watched_failed),
                    isError = true
                )
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKey)
            }
        }
    }

    /**
     * Writes an episode the account already watched into the open rewatch run.
     *
     * The mark goes through the same history write as a first watch; Simkl turns a mark of an
     * already watched episode into a repeat viewing and pins the run the account holds. The local
     * watched state does not change, so the episode stays watched after the mark.
     */
    private fun markEpisodeRewatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val season = video.season ?: return
        val episode = video.episode ?: return
        val pendingKey = episodePendingKey(video)
        if (_uiState.value.episodeWatchedPendingKeys.contains(pendingKey)) return

        seasonSelectionMode = seasonSelectionMode.afterEpisodeWatchedChange()
        viewModelScope.launch {
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKey)
            }
            runCatching {
                // Only Simkl hears about this one: a rewatch is its concept, and the shared mark
                // path would also write the viewing to Trakt or MDBList.
                val media = buildTrackingMediaReference(
                    contentType = meta.apiType,
                    parentMetaId = _effectiveContentId.value,
                    videoId = video.id,
                    title = meta.name,
                    releaseInfo = meta.releaseInfo,
                    seasonNumber = season,
                    episodeNumber = episode,
                    episodeTitle = video.title
                )
                val result = simklTrackingHistoryWriter.addToHistory(
                    profileId = profileManager.activeProfileId.value,
                    // The user picked the rewatch action, so the write says so. The writer still
                    // owns the mode and plan gate and pins the open run only where it can take one.
                    items = listOf(TrackingHistoryItem(media = media, isRewatch = true))
                )
                check(result.notFoundCount == 0) { "Simkl did not match the episode" }
                val rewatchStatus = result.resolutions
                    .firstOrNull { resolution -> resolution.rewatchStatus != null }
                    ?.rewatchStatus
                    ?.trim()
                    ?.lowercase()
                when {
                    simklHistoryRewatchWasRecorded(rewatchStatus, result.addedCount) -> showMessage(
                        localizedContext.getString(R.string.detail_episode_marked_rewatched)
                    )
                    rewatchStatus == "too_soon" -> showMessage(
                        message = localizedContext.getString(R.string.detail_rewatch_too_soon),
                        isError = true
                    )
                    // A history write inside the 2-day gap can still echo the active session, so
                    // the missing added episode, not the status alone, says it did not book it.
                    else -> showMessage(
                        message = localizedContext.getString(R.string.detail_rewatch_not_recorded),
                        isError = true
                    )
                }
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(com.nuvio.tv.R.string.detail_error_update_episode_watched_failed),
                    isError = true
                )
            }
            // The writer reads the run this write opened or extended back from the sessions and
            // adopts it, so a second full sync here would only duplicate that read.
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKey)
            }
        }
    }

    /**
     * Drops the visible rewatch of an episode without touching its original watch.
     *
     * The removal names the rewatch session the episode belongs to, so Simkl deletes only that
     * viewing. The writer reads the session from the account snapshot; when it cannot name one, no
     * request is sent.
     */
    private fun unmarkEpisodeRewatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val season = video.season ?: return
        val episode = video.episode ?: return
        val pendingKey = episodePendingKey(video)
        if (_uiState.value.episodeWatchedPendingKeys.contains(pendingKey)) return

        seasonSelectionMode = seasonSelectionMode.afterEpisodeWatchedChange()
        viewModelScope.launch {
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKey)
            }
            runCatching {
                val media = buildTrackingMediaReference(
                    contentType = meta.apiType,
                    parentMetaId = _effectiveContentId.value,
                    videoId = video.id,
                    title = meta.name,
                    releaseInfo = meta.releaseInfo,
                    seasonNumber = season,
                    episodeNumber = episode,
                    episodeTitle = video.title
                )
                val result = simklTrackingHistoryWriter.removeRewatchFromHistory(
                    profileId = profileManager.activeProfileId.value,
                    items = listOf(media)
                )
                check(result != null && result.notFoundCount == 0) {
                    "Simkl did not find the rewatch to remove"
                }
                // The committed receipt dropped the episode from the running session; re-read the
                // set so the original watch loses its R marker at once.
                refreshRewatchEpisodes()
                showMessage(localizedContext.getString(R.string.detail_episode_marked_not_rewatched))
            }.onFailure { error ->
                showMessage(
                    message = error.message ?: context.getString(R.string.detail_error_update_episode_watched_failed),
                    isError = true
                )
            }
            // The removed viewing is not gone from the snapshot until a read sees it; re-deriving
            // only re-reads what is already stored.
            runCatching {
                delay(1_500)
                simklSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
            }.onFailure { error ->
                Log.w(TAG, "Could not refresh Simkl after a rewatch removal", error)
            }
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKey)
            }
        }
    }

    fun isSeasonFullyWatched(season: Int): Boolean {
        val state = _uiState.value
        val meta = state.meta ?: return false
        // For "other" type, use episodesForSeason which has synthetic season/episode.
        // For regular series, use meta.videos to support checking any season.
        val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
            state.episodesForSeason.filter { it.season == season && it.episode != null }
        } else {
            meta.videos.filter { it.season == season && it.episode != null }
        }
        if (episodes.isEmpty()) return false
        return episodes.all { video ->
            val s = video.season ?: return@all false
            val e = video.episode ?: return@all false
            state.episodeProgressMap[s to e]?.isCompleted() == true
                || state.watchedEpisodes.contains(s to e)
        }
    }

    private fun markSeasonWatched(season: Int) {
        val meta = _uiState.value.meta ?: return
        seasonSelectionMode = SeasonSelectionMode.MANUAL
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season == season && it.episode != null }
            } else {
                meta.videos.filter { it.season == season && it.episode != null }
            }
            val unwatched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_episodes_watched))
                return@launch
            }

            val optimisticKeys = unwatched.map { it.season!! to it.episode!! }.toSet()
            _optimisticUnmarks -= optimisticKeys
            _optimisticMarks += optimisticKeys

            val pendingKeys = unwatched.map { episodePendingKey(it) }.toSet()
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKeys)
            }

            runCatching {
                val progressList = unwatched.map { buildCompletedEpisodeProgress(meta, it) }
                watchProgressRepository.markAsCompletedBatch(progressList)
            }.onFailure { error ->
                Log.w(TAG, "Failed to batch mark season $season as watched: ${error.message}")
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKeys)
            }
            reevaluateSeriesWatchedBadge()
            showMessage(localizedContext.getString(R.string.detail_marked_episodes_watched, unwatched.size))
        }
    }

    private fun markSeasonUnwatched(season: Int) {
        val meta = _uiState.value.meta ?: return
        seasonSelectionMode = SeasonSelectionMode.MANUAL
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season == season && it.episode != null }
            } else {
                meta.videos.filter { it.season == season && it.episode != null }
            }
            val watched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
            }
            if (watched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_no_watched_episodes))
                return@launch
            }

            val optimisticKeys = watched.map { it.season!! to it.episode!! }.toSet()
            _optimisticMarks -= optimisticKeys
            _optimisticUnmarks += optimisticKeys

            val pendingKeys = watched.map { episodePendingKey(it) }.toSet()
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKeys)
            }

            runCatching {
                val episodeTriples = watched.map { Triple(it.season!!, it.episode!!, it.id) }
                watchProgressRepository.removeFromHistoryBatch(
                    contentId = _effectiveContentId.value,
                    videoId = resolveFallbackVideoId(),
                    episodes = episodeTriples
                )
            }.onFailure { error ->
                Log.w(TAG, "Failed to batch unmark season $season: ${error.message}")
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKeys)
            }
            reevaluateSeriesWatchedBadge()
            showMessage(localizedContext.getString(R.string.detail_marked_episodes_unwatched, watched.size))
        }
    }

    private fun markPreviousEpisodesWatched(video: Video) {
        val meta = _uiState.value.meta ?: return
        val targetSeason = video.season ?: return
        val targetEpisode = video.episode ?: return

        viewModelScope.launch {
            val previous = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { v ->
                    v.season == targetSeason && v.episode != null && v.episode < targetEpisode
                }
            } else {
                meta.videos.filter { v ->
                    v.season == targetSeason && v.episode != null && v.episode < targetEpisode
                }
            }
            val unwatched = previous.filter { v ->
                val s = v.season!!
                val e = v.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_previous_watched))
                return@launch
            }

            seasonSelectionMode = seasonSelectionMode.afterEpisodeWatchedChange()
            val optimisticKeys = unwatched.map { it.season!! to it.episode!! }.toSet()
            _optimisticUnmarks -= optimisticKeys
            _optimisticMarks += optimisticKeys

            val pendingKeys = unwatched.map { episodePendingKey(it) }.toSet()
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKeys)
            }

            runCatching {
                val progressList = unwatched.map { buildCompletedEpisodeProgress(meta, it) }
                watchProgressRepository.markAsCompletedBatch(progressList)
            }.onFailure { error ->
                Log.w(TAG, "Failed to batch mark previous episodes as watched: ${error.message}")
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKeys)
            }
            reevaluateSeriesWatchedBadge()
            showMessage(localizedContext.getString(R.string.detail_marked_previous_watched, unwatched.size))
        }
    }

    private fun markPreviousSeasonsWatched(targetSeason: Int) {
        val meta = _uiState.value.meta ?: return
        seasonSelectionMode = SeasonSelectionMode.MANUAL
        viewModelScope.launch {
            val episodes = if (meta.apiType.equals("other", ignoreCase = true)) {
                _uiState.value.episodesForSeason.filter { it.season != null && it.season < targetSeason && it.season > 0 && it.episode != null }
            } else {
                meta.videos.filter { it.season != null && it.season < targetSeason && it.season > 0 && it.episode != null }
            }
            val unwatched = episodes.filter { video ->
                val s = video.season!!
                val e = video.episode!!
                val isWatched = _uiState.value.episodeProgressMap[s to e]?.isCompleted() == true
                    || _uiState.value.watchedEpisodes.contains(s to e)
                !isWatched
            }
            if (unwatched.isEmpty()) {
                showMessage(localizedContext.getString(R.string.detail_all_previous_seasons_watched))
                return@launch
            }

            val optimisticKeys = unwatched.map { it.season!! to it.episode!! }.toSet()
            _optimisticUnmarks -= optimisticKeys
            _optimisticMarks += optimisticKeys

            val pendingKeys = unwatched.map { episodePendingKey(it) }.toSet()
            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys + pendingKeys)
            }

            runCatching {
                val progressList = unwatched.map { buildCompletedEpisodeProgress(meta, it) }
                watchProgressRepository.markAsCompletedBatch(progressList)
            }.onFailure { error ->
                Log.w(TAG, "Failed to batch mark previous seasons as watched: ${error.message}")
            }

            _uiState.update {
                it.copy(episodeWatchedPendingKeys = it.episodeWatchedPendingKeys - pendingKeys)
            }
            reevaluateSeriesWatchedBadge()
            showMessage(localizedContext.getString(R.string.detail_marked_episodes_watched, unwatched.size))
        }
    }

    private fun resolveFallbackVideoId(): String? {
        val meta = _uiState.value.meta ?: return null
        return meta.imdbId?.takeIf { it != itemId && it.isNotBlank() }
    }

    private fun buildCompletedMovieProgress(meta: Meta): WatchProgress {
        return WatchProgress(
            contentId = _effectiveContentId.value,
            contentType = meta.apiType,
            name = meta.name,
            poster = meta.poster,
            backdrop = meta.backdropUrl,
            logo = meta.logo,
            videoId = meta.id,
            season = null,
            episode = null,
            episodeTitle = null,
            position = 1L,
            duration = 1L,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }

    private fun buildCompletedEpisodeProgress(meta: Meta, video: Video): WatchProgress {
        val runtimeMs = video.runtime?.toLong()?.times(60_000L) ?: 1L
        return WatchProgress(
            contentId = _effectiveContentId.value,
            contentType = meta.apiType,
            name = meta.name,
            poster = meta.poster,
            backdrop = video.thumbnail ?: meta.backdropUrl,
            logo = meta.logo,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            episodeTitle = video.title,
            position = runtimeMs,
            duration = runtimeMs,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }

    private fun episodePendingKey(video: Video): String {
        return "${video.id}:${video.season ?: -1}:${video.episode ?: -1}"
    }

    private fun showMessage(message: String, isError: Boolean = false) {
        _uiState.update { state ->
            if (state.userMessage == message && state.userMessageIsError == isError) {
                state
            } else {
                state.copy(
                    userMessage = message,
                    userMessageIsError = isError
                )
            }
        }
    }

    private fun clearMessage() {
        _uiState.update { state ->
            if (state.userMessage == null && !state.userMessageIsError) {
                state
            } else {
                state.copy(userMessage = null, userMessageIsError = false)
            }
        }
    }

    private fun extractImdbId(rawId: String?): String? {
        if (rawId.isNullOrBlank()) return null
        val normalized = rawId.trim()
        return if (normalized.startsWith("tt", ignoreCase = true)) {
            normalized.substringBefore(':')
        } else {
            null
        }
    }

    private fun Meta.toLibraryEntryInput(): LibraryEntryInput {
        val year = Regex("(\\d{4})").find(releaseInfo ?: "")
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        val parsedIds = parseContentIds(id)
        return LibraryEntryInput(
            itemId = id,
            itemType = apiType,
            title = name,
            year = year,
            traktId = parsedIds.trakt,
            imdbId = parsedIds.imdb,
            tmdbId = parsedIds.tmdb,
            poster = poster,
            posterShape = posterShape,
            background = background,
            logo = logo,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres,
            addonBaseUrl = preferredAddonBaseUrl
        )
    }

    fun getNextEpisodeInfo(): String? {
        val nextToWatch = _uiState.value.nextToWatch
        return nextToWatch?.displayText
    }

    // --- Trailer ---

    private fun applyTrailerHandoff() {
        val transfer = backgroundTrailerController.pendingTransfer(itemId)
        val poolHandoff = if (transfer == null) trailerPlayerPool.peekHandoff(itemId) else null
        if (transfer == null && poolHandoff == null) return
        if (isServerItem || !AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
            backgroundTrailerController.cancelTransfer(itemId)
            trailerPlayerPool.cancelHandoff(itemId)
            return
        }
        val playInBackground = trailerPlayerPool.playInBackgroundPreference
        trailerHandoffActive = true
        trailerHasPlayed = true
        handoffTrailerYoutubeKey = transfer?.youtubeKey ?: poolHandoff?.youtubeKey
        _uiState.update { state ->
            state.copy(
                trailerUrl = transfer?.videoUrl ?: poolHandoff?.videoUrl,
                trailerAudioUrl = transfer?.audioUrl ?: poolHandoff?.audioUrl,
                isTrailerLoading = false
            )
        }
        setTrailerPlaybackState(
            isPlaying = !playInBackground,
            showControls = false,
            hideLogo = false,
            isBackgroundPlaying = playInBackground
        )
    }

    private fun withHandoffTrailer(meta: Meta): Meta {
        val key = handoffTrailerYoutubeKey?.takeIf { it.isNotBlank() } ?: return meta
        if (meta.trailers.any { it.ytId == key }) return meta
        return meta.copy(trailers = listOf(MetaTrailer(type = "Trailer", ytId = key)) + meta.trailers)
    }

    private fun fetchTrailerUrl() {
        if (isServerItem) return
        if (trailerHandoffActive) return
        val meta = _uiState.value.meta ?: return

        trailerFetchJob?.cancel()
        trailerFetchJob = viewModelScope.launch {
            _uiState.update { state ->
                if (state.isTrailerLoading) state else state.copy(isTrailerLoading = true)
            }

            val year = meta.releaseInfo?.let { info ->
                if (info.isBlank()) null
                else Regex("""\b(19|20)\d{2}\b""").find(info)?.value
            }

            val tmdbId = try {
                tmdbService.ensureTmdbId(meta.id, meta.apiType, fallbackImdbId = meta.imdbId)
            } catch (_: Exception) {
                null
            }

            val inAppSource = if (AppFeaturePolicy.inAppTrailerPlaybackEnabled) {
                trailerService.getTrailerPlaybackSource(
                    title = meta.name,
                    year = year,
                    tmdbId = tmdbId,
                    type = meta.apiType
                ) ?: meta.trailerUrls.firstOrNull()?.let { url ->
                    com.nuvio.tv.data.trailer.TrailerPlaybackSource(videoUrl = url)
                } ?: meta.trailerYtIds.firstOrNull()?.let { ytId ->
                    trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                        youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                        title = meta.name,
                        year = year
                    )
                }
            } else {
                null
            }
            val externalSource = if (inAppSource == null && !AppFeaturePolicy.youTubeTrailerPlaybackEnabled) {
                val externalUrl = if (AppFeaturePolicy.externalTrailerPlaybackEnabled) {
                    trailerService.getExternalTrailerUrl(
                        tmdbId = tmdbId,
                        type = meta.apiType
                    ) ?: meta.trailerUrls.firstOrNull() ?: meta.trailerYtIds.firstOrNull()?.let { ytId ->
                        "https://www.youtube.com/watch?v=$ytId"
                    }
                } else {
                    null
                }
                externalUrl?.let { com.nuvio.tv.data.trailer.TrailerPlaybackSource(videoUrl = it) }
            } else {
                null
            }
            trailerUrlIsExternal = inAppSource == null && externalSource != null
            val source = inAppSource ?: externalSource
            val url = source?.videoUrl
            val audioUrl = source?.audioUrl

            _uiState.update { state ->
                if (state.trailerUrl == url &&
                    state.trailerAudioUrl == audioUrl &&
                    !state.isTrailerLoading
                ) {
                    state
                } else {
                    state.copy(
                        trailerUrl = url,
                        trailerAudioUrl = audioUrl,
                        isTrailerLoading = false
                    )
                }
            }

            if (url != null && isPlayButtonFocused && AppFeaturePolicy.inAppTrailerPlaybackEnabled && !trailerUrlIsExternal) {
                startIdleTimer()
            }
        }
    }

    private fun startIdleTimer() {
        idleTimerJob?.cancel()
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled || trailerUrlIsExternal) return

        val state = _uiState.value
        if (state.trailerUrl == null || state.isTrailerPlaying || state.isBackgroundTrailerPlaying) return
        if (!trailerAutoplayEnabled) return
        if (trailerHasPlayed) return
        if (!isPlayButtonFocused) return

        idleTimerJob = viewModelScope.launch {
            delay(trailerDelayMs)
            setTrailerPlaybackState(
                isPlaying = !trailerPlayInBackground,
                showControls = false,
                hideLogo = false,
                isBackgroundPlaying = trailerPlayInBackground
            )
        }
    }

    private fun handlePlayButtonFocused() {
        if (isPlayButtonFocused) return
        isPlayButtonFocused = true
        startIdleTimer()
    }

    private fun handleUserInteraction() {
        val state = _uiState.value
        val shouldStopAutoTrailer = state.isTrailerPlaying && !state.showTrailerControls
        val hasActiveIdleTimer = idleTimerJob?.isActive == true
        if (!isPlayButtonFocused && !hasActiveIdleTimer && !shouldStopAutoTrailer) {
            return
        }

        idleTimerJob?.cancel()
        isPlayButtonFocused = false

        if (shouldStopAutoTrailer) {
            trailerHasPlayed = true
            setTrailerPlaybackState(
                isPlaying = false,
                showControls = false,
                hideLogo = false
            )
        }
    }

    private fun handleLifecyclePause() {
        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        dismissSharedTrailerOverlay()
        val state = _uiState.value
        if ((state.isTrailerPlaying && !state.showTrailerControls) || state.isBackgroundTrailerPlaying) {
            trailerHasPlayed = true
            setTrailerPlaybackState(isPlaying = false, showControls = false, hideLogo = false)
        }
    }

    private fun handleTrailerButtonClick() {
        val state = _uiState.value
        if (state.trailerUrl.isNullOrBlank()) return
        if (!AppFeaturePolicy.inAppTrailerPlaybackEnabled || trailerUrlIsExternal) {
            openExternalTrailer(state.trailerUrl)
            return
        }
        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        setTrailerPlaybackState(
            isPlaying = true,
            showControls = true,
            hideLogo = true
        )
    }

    private fun handleTrailerEnded() {
        trailerHasPlayed = true
        isPlayButtonFocused = false
        setTrailerPlaybackState(
            isPlaying = false,
            showControls = false,
            hideLogo = false
        )
    }

    private fun handleTrailerBackPress() {
        val continueInBackground = shouldContinueTrailerInBackgroundOnBack(
            isTrailerPlaying = _uiState.value.isTrailerPlaying,
            autoplayEnabled = trailerAutoplayEnabled,
            playInBackground = trailerPlayInBackground
        )
        if (!continueInBackground) {
            handleTrailerEnded()
            return
        }
        // Hand the running trailer back to the detail page without restarting it.
        trailerHasPlayed = true
        isPlayButtonFocused = false
        idleTimerJob?.cancel()
        setTrailerPlaybackState(
            isPlaying = false,
            showControls = false,
            hideLogo = false,
            isBackgroundPlaying = true
        )
    }

    private fun handleSharedTrailerSelected(trailer: MetaTrailer) {
        val ytId = trailer.ytId?.trim().orEmpty()
        val directUrl = trailer.url?.trim()?.takeIf { ytId.isBlank() && it.isNotBlank() }
        if (ytId.isBlank() && directUrl == null) {
            _uiState.update { state ->
                state.copy(
                    isSharedTrailerOverlayVisible = true,
                    isSharedTrailerLoading = false,
                    sharedTrailerUrl = null,
                    sharedTrailerAudioUrl = null,
                    sharedTrailerErrorMessage = localizedContext.getString(R.string.detail_trailer_error),
                    selectedSharedTrailer = trailer
                )
            }
            return
        }

        val playsInApp = AppFeaturePolicy.inAppTrailerPlaybackEnabled &&
            (directUrl != null || AppFeaturePolicy.youTubeTrailerPlaybackEnabled)
        if (!playsInApp && AppFeaturePolicy.externalTrailerPlaybackEnabled) {
            openExternalTrailer(directUrl ?: "https://www.youtube.com/watch?v=$ytId")
            return
        }

        idleTimerJob?.cancel()
        isPlayButtonFocused = false
        if (_uiState.value.isTrailerPlaying || _uiState.value.isBackgroundTrailerPlaying) {
            setTrailerPlaybackState(
                isPlaying = false,
                showControls = false,
                hideLogo = false
            )
        }

        if (directUrl != null) {
            _uiState.update { state ->
                state.copy(
                    isSharedTrailerOverlayVisible = true,
                    isSharedTrailerLoading = false,
                    sharedTrailerUrl = directUrl,
                    sharedTrailerAudioUrl = null,
                    sharedTrailerErrorMessage = null,
                    selectedSharedTrailer = trailer
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                isSharedTrailerOverlayVisible = true,
                isSharedTrailerLoading = true,
                sharedTrailerUrl = null,
                sharedTrailerAudioUrl = null,
                sharedTrailerErrorMessage = null,
                selectedSharedTrailer = trailer
            )
        }

        viewModelScope.launch {
            val meta = _uiState.value.meta
            val year = meta?.releaseInfo?.let { info ->
                if (info.isBlank()) null else Regex("""\b(19|20)\d{2}\b""").find(info)?.value
            }
            val source = trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                title = meta?.name,
                year = year
            )

            _uiState.update { state ->
                if (state.selectedSharedTrailer?.playbackKey != trailer.playbackKey) {
                    state
                } else {
                    state.copy(
                        isSharedTrailerOverlayVisible = true,
                        isSharedTrailerLoading = false,
                        sharedTrailerUrl = source?.videoUrl,
                        sharedTrailerAudioUrl = source?.audioUrl,
                        sharedTrailerErrorMessage = if (source == null) {
                            localizedContext.getString(R.string.detail_trailer_error)
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }

    private fun openExternalTrailer(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private fun retrySharedTrailer() {
        _uiState.value.selectedSharedTrailer?.let(::handleSharedTrailerSelected)
    }

    private fun dismissSharedTrailerOverlay() {
        _uiState.update { state ->
            state.copy(
                isSharedTrailerOverlayVisible = false,
                isSharedTrailerLoading = false,
                sharedTrailerUrl = null,
                sharedTrailerAudioUrl = null,
                sharedTrailerErrorMessage = null
            )
        }
    }

    private fun mergeTrailers(existing: List<MetaTrailer>, incoming: List<MetaTrailer>): List<MetaTrailer> {
        if (existing.isEmpty()) return incoming.distinctBy { it.playbackKey ?: it.name ?: it.type ?: "" }
        if (incoming.isEmpty()) return existing

        val merged = LinkedHashMap<String, MetaTrailer>()

        fun keyOf(trailer: MetaTrailer): String {
            val yt = trailer.ytId?.trim().orEmpty()
            if (yt.isNotBlank()) return "yt:$yt"
            val url = trailer.url?.trim().orEmpty()
            if (url.isNotBlank()) return "url:$url"
            val fallback = listOf(trailer.name, trailer.type, trailer.lang)
                .joinToString("|") { it?.trim()?.lowercase().orEmpty() }
            return "meta:$fallback"
        }

        incoming.forEach { trailer -> merged.putIfAbsent(keyOf(trailer), trailer) }
        existing.forEach { trailer -> merged.putIfAbsent(keyOf(trailer), trailer) }
        return merged.values.toList()
    }

    override fun onCleared() {
        super.onCleared()
        idleTimerJob?.cancel()
        trailerFetchJob?.cancel()
        nextToWatchJob?.cancel()
    }
}
