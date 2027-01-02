package com.nuvio.tv.ui.screens.home

import android.util.Log
import android.widget.Toast
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.mergeTrackingMembershipWithTabs
import com.nuvio.tv.core.tracking.toggleTrackingMembershipSelection
import com.nuvio.tv.core.util.withAppLocale
import com.nuvio.tv.data.repository.parseContentIds
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.libraryToggleMessage
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun HomeViewModel.observeLibraryState() {
    viewModelScope.launch {
        libraryRepository.sourceMode
            .distinctUntilChanged()
            .collectLatest { sourceMode ->
                _uiState.update { state ->
                    if (state.librarySourceMode == sourceMode) state else state.copy(librarySourceMode = sourceMode)
                }
            }
    }

    viewModelScope.launch {
        libraryRepository.membershipListTabs
            .distinctUntilChanged()
            .collectLatest { tabs ->
                _uiState.update { state ->
                    val filteredMembership = mergeTrackingMembershipWithTabs(
                        tabs = tabs,
                        membership = state.posterListPickerMembership
                    )
                    if (
                        state.libraryListTabs == tabs &&
                        state.posterListPickerMembership == filteredMembership
                    ) {
                        state
                    } else {
                        state.copy(
                            libraryListTabs = tabs,
                            posterListPickerMembership = filteredMembership
                        )
                    }
                }
            }
    }
}

fun HomeViewModel.refreshPosterLibraryStatus(item: MetaPreview) {
    viewModelScope.launch { updatePosterLibraryMembership(item.id, item.apiType) }
}

fun HomeViewModel.togglePosterLibrary(item: MetaPreview, addonBaseUrl: String?) {
    val statusKey = homeItemStatusKey(item.id, item.apiType)
    if (statusKey in _uiState.value.posterLibraryPending) return

    _uiState.update { state ->
        state.copy(posterLibraryPending = state.posterLibraryPending + statusKey)
    }

    viewModelScope.launch {
        val wasInLibrary = runCatching {
            libraryRepository.isInLibrary(item.id, item.apiType).first()
        }.getOrDefault(false)
        applyPosterLibraryToggle(item.toLibraryEntryInput(addonBaseUrl), wasInLibrary, emptySet())
        _uiState.update { state ->
            state.copy(posterLibraryPending = state.posterLibraryPending - statusKey)
        }
    }
}

private suspend fun HomeViewModel.applyPosterLibraryToggle(
    input: LibraryEntryInput,
    wasInLibrary: Boolean,
    confirmedRemovalProviders: Set<TrackingProviderId>
) {
    runCatching {
        libraryRepository.toggleDefault(input, confirmedRemovalProviders)
    }.onSuccess { result ->
        if (result.requiresRemovalConfirmation) {
            pendingPosterLibraryToggle = input
            _uiState.update { state ->
                state.copy(
                    posterListPickerTitle = input.title,
                    posterListPickerRemovalConfirmations = result.requiredRemovalConfirmations
                )
            }
        } else {
            pendingPosterLibraryToggle = null
            _uiState.update { state -> state.copy(posterListPickerRemovalConfirmations = emptyList()) }
            val message = appContext.withAppLocale().libraryToggleMessage(wasInLibrary, result.addedStatus)
            Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
        }
    }.onFailure { error ->
        Log.w(HomeViewModel.TAG, "Failed to toggle poster library for ${input.itemId}: ${error.message}")
        pendingPosterLibraryToggle = null
        _uiState.update { state -> state.copy(posterListPickerRemovalConfirmations = emptyList()) }
    }
    updatePosterLibraryMembership(input.itemId, input.itemType)
}

private suspend fun HomeViewModel.updatePosterLibraryMembership(itemId: String, itemType: String) {
    val statusKey = homeItemStatusKey(itemId, itemType)
    runCatching {
        libraryRepository.isInLibrary(itemId, itemType).first()
    }.onSuccess { isInLibrary ->
        _uiState.update { state ->
            if (state.posterLibraryMembership[statusKey] == isInLibrary) {
                state
            } else {
                state.copy(posterLibraryMembership = state.posterLibraryMembership + (statusKey to isInLibrary))
            }
        }
    }
}

fun HomeViewModel.openPosterListPicker(item: MetaPreview, addonBaseUrl: String?) {
    val input = item.toLibraryEntryInput(addonBaseUrl)
    activePosterListPickerInput = input

    _uiState.update { state ->
        state.copy(
            showPosterListPicker = true,
            posterListPickerTitle = item.name,
            posterListPickerContentType = item.apiType,
            posterListPickerPending = true,
            posterListPickerError = null,
            posterListPickerRemovalConfirmations = emptyList(),
            posterListPickerMembership = mergeTrackingMembershipWithTabs(
                tabs = state.libraryListTabs,
                membership = emptyMap()
            )
        )
    }

    viewModelScope.launch {
        runCatching {
            libraryRepository.getMembershipSnapshot(input)
        }.onSuccess { snapshot ->
            _uiState.update { state ->
                state.copy(
                    showPosterListPicker = true,
                    posterListPickerPending = false,
                    posterListPickerError = null,
                    posterListPickerMembership = mergeTrackingMembershipWithTabs(
                        tabs = state.libraryListTabs,
                        membership = snapshot.listMembership
                    )
                )
            }
        }.onFailure { error ->
            Log.w(HomeViewModel.TAG, "Failed to load poster list picker for ${item.id}: ${error.message}")
            _uiState.update { state ->
                state.copy(
                    showPosterListPicker = true,
                    posterListPickerPending = false,
                    posterListPickerError = error.message ?: appContext.getString(com.nuvio.tv.R.string.home_poster_lists_error_load_failed)
                )
            }
        }
    }
}

fun HomeViewModel.togglePosterListPickerMembership(listKey: String) {
    _uiState.update { state ->
        val updatedMembership = toggleTrackingMembershipSelection(
            tabs = state.libraryListTabs,
            membership = state.posterListPickerMembership,
            listKey = listKey,
            contentType = state.posterListPickerContentType
        ) ?: return@update state
        state.copy(
            posterListPickerMembership = updatedMembership,
            posterListPickerError = null
        )
    }
}

fun HomeViewModel.savePosterListPickerMembership() {
    if (_uiState.value.posterListPickerPending) return
    val input = activePosterListPickerInput ?: return
    val changes = ListMembershipChanges(
        desiredMembership = _uiState.value.posterListPickerMembership
    )

    viewModelScope.launch {
        _uiState.update { state ->
            state.copy(
                posterListPickerPending = true,
                posterListPickerError = null
            )
        }

        runCatching {
            libraryRepository.applyMembershipChanges(
                item = input,
                changes = changes
            )
        }.onSuccess { result ->
            if (result.requiresRemovalConfirmation) {
                pendingPosterListPickerChanges = changes
                _uiState.update { state ->
                    state.copy(
                        posterListPickerPending = false,
                        posterListPickerRemovalConfirmations = result.requiredRemovalConfirmations
                    )
                }
            } else {
                closePosterListPickerAfterSave(changes)
            }
        }.onFailure { error ->
            Log.w(HomeViewModel.TAG, "Failed to save poster list picker: ${error.message}")
            _uiState.update { state ->
                state.copy(
                    posterListPickerPending = false,
                    posterListPickerError = error.message ?: appContext.getString(com.nuvio.tv.R.string.home_poster_lists_error_update_failed)
                )
            }
        }
    }
}

fun HomeViewModel.confirmPosterListPickerRemoval() {
    if (_uiState.value.posterListPickerPending) return
    val confirmations = _uiState.value.posterListPickerRemovalConfirmations
    if (confirmations.isEmpty()) return
    pendingPosterLibraryToggle?.let { toggleInput ->
        viewModelScope.launch {
            _uiState.update { it.copy(posterListPickerPending = true) }
            applyPosterLibraryToggle(
                input = toggleInput,
                wasInLibrary = true,
                confirmedRemovalProviders = confirmations.mapTo(
                    linkedSetOf(),
                    TrackingMembershipRemovalConfirmation::providerId
                )
            )
            _uiState.update { it.copy(posterListPickerPending = false) }
        }
        return
    }
    val input = activePosterListPickerInput ?: return
    val changes = pendingPosterListPickerChanges ?: return

    viewModelScope.launch {
        _uiState.update { it.copy(posterListPickerPending = true) }
        runCatching {
            libraryRepository.applyMembershipChanges(
                item = input,
                changes = changes,
                confirmedRemovalProviders = confirmations.mapTo(
                    linkedSetOf(),
                    TrackingMembershipRemovalConfirmation::providerId
                )
            )
        }.onSuccess { result ->
            if (result.requiresRemovalConfirmation) {
                _uiState.update {
                    it.copy(
                        posterListPickerPending = false,
                        posterListPickerRemovalConfirmations = result.requiredRemovalConfirmations
                    )
                }
            } else {
                closePosterListPickerAfterSave(changes)
            }
        }.onFailure { error ->
            Log.w(HomeViewModel.TAG, "Failed to confirm poster list removal: ${error.message}")
            _uiState.update {
                it.copy(
                    posterListPickerPending = false,
                    posterListPickerRemovalConfirmations = emptyList(),
                    posterListPickerError = error.message
                        ?: appContext.getString(com.nuvio.tv.R.string.home_poster_lists_error_update_failed)
                )
            }
        }
    }
}

fun HomeViewModel.cancelPosterListPickerRemoval() {
    pendingPosterListPickerChanges = null
    pendingPosterLibraryToggle = null
    _uiState.update { it.copy(posterListPickerRemovalConfirmations = emptyList()) }
}

fun HomeViewModel.dismissPosterListPicker() {
    activePosterListPickerInput = null
    pendingPosterListPickerChanges = null
    _uiState.update { state ->
        state.copy(
            showPosterListPicker = false,
            posterListPickerPending = false,
            posterListPickerError = null,
            posterListPickerTitle = null,
            posterListPickerContentType = null,
            posterListPickerRemovalConfirmations = emptyList()
        )
    }
}

private fun HomeViewModel.closePosterListPickerAfterSave(changes: ListMembershipChanges) {
    val savedInput = activePosterListPickerInput
    val anyListSelected = changes.desiredMembership.values.any { it }
    activePosterListPickerInput = null
    pendingPosterListPickerChanges = null
    _uiState.update { state ->
        val updatedMembership = savedInput?.let { input ->
            state.posterLibraryMembership + (homeItemStatusKey(input.itemId, input.itemType) to anyListSelected)
        } ?: state.posterLibraryMembership
        state.copy(
            showPosterListPicker = false,
            posterListPickerPending = false,
            posterListPickerError = null,
            posterListPickerTitle = null,
            posterListPickerContentType = null,
            posterListPickerRemovalConfirmations = emptyList(),
            posterLibraryMembership = updatedMembership
        )
    }
}

fun HomeViewModel.togglePosterMovieWatched(item: MetaPreview) {
    if (isSeriesLikeType(item.apiType)) return
    val statusKey = homeItemStatusKey(item.id, item.apiType)
    if (statusKey in _uiState.value.movieWatchedPending) return

    _uiState.update { state ->
        state.copy(movieWatchedPending = state.movieWatchedPending + statusKey)
    }

    viewModelScope.launch {
        val currentlyWatched = _uiState.value.movieWatchedStatus[statusKey] == true
        runCatching {
            if (currentlyWatched) {
                watchProgressRepository.removeFromHistory(item.id, videoId = item.imdbId)
            } else {
                watchProgressRepository.markAsCompleted(buildCompletedMovieProgress(item))
            }
        }.onFailure { error ->
            Log.w(HomeViewModel.TAG, "Failed to toggle poster watched status for ${item.id}: ${error.message}")
        }
        _uiState.update { state ->
            state.copy(movieWatchedPending = state.movieWatchedPending - statusKey)
        }
    }
}

private fun buildCompletedMovieProgress(item: MetaPreview): WatchProgress {
    return WatchProgress(
        contentId = item.id,
        contentType = item.apiType,
        name = item.name,
        poster = item.poster,
        backdrop = item.backdropUrl,
        logo = item.logo,
        videoId = item.id,
        season = null,
        episode = null,
        episodeTitle = null,
        position = 1L,
        duration = 1L,
        lastWatched = System.currentTimeMillis(),
        progressPercent = 100f
    )
}

fun HomeViewModel.togglePosterSeriesWatched(item: MetaPreview) {
    val isSeries = item.apiType.equals("series", ignoreCase = true) ||
        item.apiType.equals("tv", ignoreCase = true)
    if (!isSeries) return
    val statusKey = homeItemStatusKey(item.id, item.apiType)
    if (statusKey in _uiState.value.movieWatchedPending) return

    val currentlyWatched = _uiState.value.movieWatchedStatus[statusKey] == true
    // The badge write comes after network and storage calls; it names the profile the toggle was made in.
    val profileId = profileManager.activeProfileId.value

    // Optimistically update the UI immediately
    _uiState.update { state ->
        state.copy(
            movieWatchedPending = state.movieWatchedPending + statusKey,
            movieWatchedStatus = state.movieWatchedStatus + (statusKey to !currentlyWatched)
        )
    }

    viewModelScope.launch {
        runCatching {
            if (currentlyWatched) {
                unmarkSeriesWatched(item, profileId)
            } else {
                markSeriesWatched(item, profileId)
            }
        }.onFailure { error ->
            Log.w(HomeViewModel.TAG, "Failed to toggle series watched for ${item.id}: ${error.message}")
            // Revert optimistic update on failure
            _uiState.update { state ->
                state.copy(
                    movieWatchedStatus = state.movieWatchedStatus + (statusKey to currentlyWatched)
                )
            }
        }
        _uiState.update { state ->
            state.copy(movieWatchedPending = state.movieWatchedPending - statusKey)
        }
    }
}

private suspend fun HomeViewModel.markSeriesWatched(item: MetaPreview, profileId: Int) {
    val episodes = fetchSeriesEpisodes(item)
    // Without episodes the only mark left is a show-level one, which trackers answer by marking
    // every episode watched. Fail instead so the optimistic badge is reverted.
    check(episodes.isNotEmpty()) { "No episodes found for ${item.id}" }

    val progressList = episodes.map { video ->
        WatchProgress(
            contentId = item.id,
            contentType = item.apiType,
            name = item.name,
            poster = item.poster,
            backdrop = item.backdropUrl,
            logo = item.logo,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            episodeTitle = video.title,
            position = 1L,
            duration = 1L,
            lastWatched = System.currentTimeMillis(),
            progressPercent = 100f
        )
    }
    watchProgressRepository.markAsCompletedBatch(progressList)
    fullyWatchedSeriesIds.updateIdsWithValidation(
        validatedIds = setOf(item.id),
        profileId = profileId,
        forceValidation = true
    ) { ids -> ids + item.id }
}

private suspend fun HomeViewModel.unmarkSeriesWatched(item: MetaPreview, profileId: Int) {
    val episodes = fetchSeriesEpisodes(item)
    if (episodes.isEmpty()) {
        watchProgressRepository.removeFromHistory(item.id, videoId = item.imdbId, contentType = "series")
        return
    }

    watchProgressRepository.removeFromHistoryBatch(
        contentId = item.id,
        videoId = item.imdbId,
        episodes = episodes.map { Triple(it.season!!, it.episode!!, it.id) }
    )
    fullyWatchedSeriesIds.updateIdsWithValidation(
        validatedIds = setOf(item.id),
        profileId = profileId,
        forceValidation = true
    ) { ids -> ids - item.id }
}

private suspend fun HomeViewModel.fetchSeriesEpisodes(item: MetaPreview): List<com.nuvio.tv.domain.model.Video> {
    val type = if (item.apiType.equals("tv", ignoreCase = true)) "series" else item.apiType
    var episodes: List<com.nuvio.tv.domain.model.Video> = emptyList()
    metaRepository.getMetaFromPrimaryAddon(type, item.id)
        .collect { networkResult ->
            if (networkResult is com.nuvio.tv.core.network.NetworkResult.Success) {
                episodes = networkResult.data.watchableEpisodes()
            }
        }
    return episodes
}

private fun MetaPreview.toLibraryEntryInput(addonBaseUrl: String?): LibraryEntryInput {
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
        simklId = parsedIds.simkl,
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
        addonBaseUrl = addonBaseUrl
    )
}
