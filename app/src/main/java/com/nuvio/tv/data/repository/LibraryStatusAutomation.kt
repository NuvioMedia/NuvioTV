package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.LibraryStatusChange
import com.nuvio.tv.domain.model.LibraryStatusRules
import com.nuvio.tv.domain.model.SavedLibraryItem
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.LibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LibraryStatusAutomation @Inject constructor(
    private val profileManager: ProfileManager,
    private val libraryPreferences: LibraryPreferences,
    private val watchProgressPreferences: WatchProgressPreferences,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val libraryRepository: LibraryRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        scope.launch {
            profileManager.activeProfileId
                .flatMapLatest { profileId -> statusChanges(profileId).map { changes -> profileId to changes } }
                .collect { (profileId, changes) ->
                    try {
                        libraryRepository.applyAutomaticStatusChanges(profileId, changes)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Failed to update library statuses for profile $profileId", error)
                    }
                }
        }
    }

    private fun statusChanges(profileId: Int): Flow<List<LibraryStatusChange>> =
        flow {
            watchedSeriesStateHolder.loadFromDisk(profileId)
            emitAll(
                combine(
                    libraryPreferences.observeItems(profileId),
                    watchProgressPreferences.observeAllProgress(profileId),
                    watchedItemsPreferences.observeAllItems(profileId),
                    watchedSeriesStateHolder.fullyWatchedSeriesIds,
                    ::StatusInputs
                )
            )
        }
            .debounce(DEBOUNCE_MS)
            .map { inputs ->
                LibraryStatusRules.changes(inputs.items, inputs.progress, inputs.watched, inputs.fullyWatchedSeriesIds)
            }
            .filter { changes -> changes.isNotEmpty() }
            .distinctUntilChanged()

    private data class StatusInputs(
        val items: List<SavedLibraryItem>,
        val progress: List<WatchProgress>,
        val watched: List<WatchedItem>,
        val fullyWatchedSeriesIds: Set<String>
    )

    private companion object {
        const val TAG = "LibraryStatusAutomation"
        const val DEBOUNCE_MS = 1_500L
    }
}
