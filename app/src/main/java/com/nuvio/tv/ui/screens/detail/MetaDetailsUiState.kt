package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.domain.model.DetailImdbRatingsVisibility
import com.nuvio.tv.domain.model.EpisodeOptionsOverlayStyle
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.TraktCommentReview
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility

enum class MoreLikeThisSource {
    TMDB,
    TRAKT,
    SIMKL
}

enum class CommentsMode {
    TITLE,
    EPISODE
}

data class MetaDetailsUiState(
    val isLoading: Boolean = true,
    val meta: Meta? = null,
    val error: String? = null,
    val selectedSeason: Int = 1,
    val seasons: List<Int> = emptyList(),
    val episodesForSeason: List<Video> = emptyList(),
    val isInLibrary: Boolean = false,
    val nextToWatch: NextToWatch? = null,
    val episodeProgressMap: Map<Pair<Int, Int>, WatchProgress> = emptyMap(),
    val trailerUrl: String? = null,
    val trailerAudioUrl: String? = null,
    val isTrailerPlaying: Boolean = false,
    val isBackgroundTrailerPlaying: Boolean = false,
    val pauseBackgroundTrailerOnScroll: Boolean = true,
    val isTrailerLoading: Boolean = false,
    val showTrailerControls: Boolean = false,
    val hideLogoDuringTrailer: Boolean = false,
    val isSharedTrailerOverlayVisible: Boolean = false,
    val isSharedTrailerLoading: Boolean = false,
    val sharedTrailerUrl: String? = null,
    val sharedTrailerAudioUrl: String? = null,
    val sharedTrailerErrorMessage: String? = null,
    val selectedSharedTrailer: MetaTrailer? = null,
    val trailerButtonEnabled: Boolean = false,
    val librarySourceMode: LibrarySourceMode = LibrarySourceMode.LOCAL,
    val libraryListTabs: List<LibraryListTab> = emptyList(),
    val isInWatchlist: Boolean = false,
    val showListPicker: Boolean = false,
    val pickerMembership: Map<String, Boolean> = emptyMap(),
    val pickerPending: Boolean = false,
    val pickerError: String? = null,
    val defaultLibraryTogglePending: Boolean = false,
    val removalConfirmations: List<TrackingMembershipRemovalConfirmation> = emptyList(),
    val isMovieWatched: Boolean = false,
    val isMovieWatchedPending: Boolean = false,
    val watchedEpisodes: Set<Pair<Int, Int>> = emptySet(),
    /**
     * The episodes the running rewatch of this item has covered, empty when no run is open. The
     * episode list marks them apart from the ones watched before the run.
     */
    val rewatchEpisodes: Set<Pair<Int, Int>> = emptySet(),
    val episodeWatchedPendingKeys: Set<String> = emptySet(),
    val blurUnwatchedEpisodes: Boolean = false,
    val seasonPostersEnabled: Boolean = false,
    val randomEpisodeEnabled: Boolean = false,
    val episodeShuffle: com.nuvio.tv.domain.model.EpisodeShuffleSettings = com.nuvio.tv.domain.model.EpisodeShuffleSettings(),
    val shufflePoolEmpty: Boolean = false,
    val episodeOptionsOverlayStyle: EpisodeOptionsOverlayStyle = EpisodeOptionsOverlayStyle.BLUR,
    val overallRatingsVisibility: HomeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
    val showFullReleaseDate: Boolean = true,
    val moreLikeThis: List<MetaPreview> = emptyList(),
    val moreLikeThisSource: MoreLikeThisSource? = null,
    val collection: List<MetaPreview> = emptyList(),
    val collectionName: String? = null,
    val relatedWatchedStatus: Map<String, Boolean> = emptyMap(),
    val episodeImdbRatings: Map<Pair<Int, Int>, Double> = emptyMap(),
    val isEpisodeRatingsLoading: Boolean = false,
    val episodeRatingsError: String? = null,
    val mdbListRatings: MDBListRatings? = null,
    val mdbListRatingOrder: List<String> = com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    val isMdbListRatingsActive: Boolean = false,
    val tmdbRating: Float? = null,
    val comments: List<TraktCommentReview> = emptyList(),
    val commentsCurrentPage: Int = 0,
    val commentsPageCount: Int = 0,
    val isCommentsLoading: Boolean = false,
    val isCommentsLoadingMore: Boolean = false,
    val commentsError: String? = null,
    val shouldShowCommentsSection: Boolean = false,
    val commentsMode: CommentsMode = CommentsMode.TITLE,
    val commentsEpisodeTarget: Video? = null,
    val selectedComment: TraktCommentReview? = null,
    val userMessage: String? = null,
    val userMessageIsError: Boolean = false
)

sealed class MetaDetailsEvent {
    data class OnSeasonSelected(val season: Int) : MetaDetailsEvent()
    data class OnEpisodeClick(val video: Video) : MetaDetailsEvent()
    data class OnCommentsModeSelected(val mode: CommentsMode) : MetaDetailsEvent()
    data class OnCommentsEpisodeSelected(val video: Video) : MetaDetailsEvent()
    data object OnPlayClick : MetaDetailsEvent()
    data object OnToggleLibrary : MetaDetailsEvent()
    data object OnRetry : MetaDetailsEvent()
    data object OnRetryComments : MetaDetailsEvent()
    data object OnLoadMoreComments : MetaDetailsEvent()
    data class OnCommentSelected(val review: TraktCommentReview) : MetaDetailsEvent()
    data class OnAdvanceCommentOverlay(val direction: Int) : MetaDetailsEvent()
    data object OnDismissCommentOverlay : MetaDetailsEvent()
    data object OnBackPress : MetaDetailsEvent()
    data object OnUserInteraction : MetaDetailsEvent()
    data object OnPlayButtonFocused : MetaDetailsEvent()
    data object OnTrailerButtonClick : MetaDetailsEvent()
    data object OnTrailerEnded : MetaDetailsEvent()
    /** User pressed Back while the full-screen trailer was showing. */
    data object OnTrailerBackPress : MetaDetailsEvent()
    /** User pressed a seek or pause key during the full-screen trailer preview. */
    data object OnTrailerTakeControls : MetaDetailsEvent()
    /** The trailer behind the page is playing: its position has started to move. */
    data object OnBackgroundTrailerPlaying : MetaDetailsEvent()
    data class OnSharedTrailerSelected(val trailer: MetaTrailer) : MetaDetailsEvent()
    data object OnDismissSharedTrailer : MetaDetailsEvent()
    data object OnRetrySharedTrailer : MetaDetailsEvent()
    data object OnToggleMovieWatched : MetaDetailsEvent()
    data class OnToggleEpisodeWatched(val video: Video) : MetaDetailsEvent()
    data class OnMarkEpisodeRewatched(val video: Video) : MetaDetailsEvent()
    data class OnUnmarkEpisodeRewatched(val video: Video) : MetaDetailsEvent()
    data class OnMarkSeasonWatched(val season: Int) : MetaDetailsEvent()
    data class OnMarkSeasonUnwatched(val season: Int) : MetaDetailsEvent()
    data class OnMarkPreviousEpisodesWatched(val video: Video) : MetaDetailsEvent()
    data class OnMarkPreviousSeasonsWatched(val season: Int) : MetaDetailsEvent()
    data object OnLibraryLongPress : MetaDetailsEvent()
    data class OnPickerMembershipToggled(val listKey: String) : MetaDetailsEvent()
    data object OnPickerSave : MetaDetailsEvent()
    data object OnPickerDismiss : MetaDetailsEvent()
    data object OnRemovalConfirmed : MetaDetailsEvent()
    data object OnRemovalCancelled : MetaDetailsEvent()
    data class OnShowMessage(val message: String, val isError: Boolean) : MetaDetailsEvent()
    data object OnClearMessage : MetaDetailsEvent()
    data object OnLifecyclePause : MetaDetailsEvent()
}
