package com.nuvio.tv.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.cloud.CloudLibraryFile
import com.nuvio.tv.core.cloud.CloudLibraryItem
import com.nuvio.tv.core.cloud.CloudLibraryItemType
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackInfo
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackContext
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackResult
import com.nuvio.tv.core.cloud.CloudLibraryPlaybackSessionStore
import com.nuvio.tv.core.cloud.CloudLibraryRepository
import com.nuvio.tv.core.cloud.CloudLibraryUiState
import com.nuvio.tv.core.player.ExternalPlaybackMetadata
import com.nuvio.tv.core.player.ExternalPlaybackTracker
import com.nuvio.tv.core.debrid.DebridProviderCapability
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.supports
import com.nuvio.tv.core.tracking.TrackingListManagementCapabilities
import com.nuvio.tv.core.tracking.TrackingLibraryProviderRegistry
import com.nuvio.tv.core.tracking.providerId
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.repository.LibraryRepository
import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.nuvio.tv.R
import java.util.Locale
import javax.inject.Inject

private val YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")
private val TYPE_TAB_ORDER = listOf("movie", "series", "tv", "show", "anime")

data class LibraryTypeTab(
    val key: String,
    val label: String
) {
    companion object {
        const val ALL_KEY = "__all__"
        val All = LibraryTypeTab(key = ALL_KEY, label = "")
    }
}

enum class LibrarySortOption(
    val key: String,
    val labelResId: Int
) {
    DEFAULT("default", R.string.library_sort_provider_order),
    ADDED_DESC("added_desc", R.string.library_sort_added_desc),
    ADDED_ASC("added_asc", R.string.library_sort_added_asc),
    RELEASED_DESC("released_desc", R.string.library_sort_released_desc),
    RELEASED_ASC("released_asc", R.string.library_sort_released_asc),
    TITLE_ASC("title_asc", R.string.library_sort_title_asc),
    TITLE_DESC("title_desc", R.string.library_sort_title_desc);

    companion object {
        val TrackingOptions = listOf(DEFAULT, ADDED_DESC, ADDED_ASC, TITLE_ASC, TITLE_DESC)
        val MdbListOptions = listOf(DEFAULT, ADDED_DESC, ADDED_ASC, RELEASED_DESC, RELEASED_ASC, TITLE_ASC, TITLE_DESC)
        val LocalOptions = listOf(ADDED_DESC, ADDED_ASC, TITLE_ASC, TITLE_DESC)
    }
}

enum class LibraryWatchedFilter(val key: String, val labelResId: Int) {
    ALL("all", R.string.library_watched_filter_all),
    WATCHED("watched", R.string.library_watched_filter_watched),
    UNWATCHED("unwatched", R.string.library_watched_filter_unwatched);
}

data class FilterOption(
    val key: String,
    val label: String,
    val count: Int
)

data class LibraryListEditorState(
    val mode: Mode,
    val listId: String? = null,
    val name: String = "",
    val description: String = "",
    val privacy: LibraryListPrivacy = LibraryListPrivacy.PRIVATE
) {
    enum class Mode {
        CREATE,
        EDIT
    }
}

data class LibraryUiState(
    val sourceMode: LibrarySourceMode = LibrarySourceMode.LOCAL,
    val allItems: List<LibraryEntry> = emptyList(),
    val visibleItems: List<LibraryEntry> = emptyList(),
    val cloudLibrary: CloudLibraryUiState = CloudLibraryUiState(),
    val visibleCloudItems: List<CloudLibraryItem> = emptyList(),
    val availableCloudProviders: List<FilterOption> = emptyList(),
    val availableCloudTypes: List<FilterOption> = emptyList(),
    val selectedCloudProviderId: String? = null,
    val selectedCloudType: CloudLibraryItemType? = null,
    /** Free-text filter applied to the cloud library only. Never queries addons or the saved list. */
    val cloudSearchQuery: String = "",
    val resolvingCloudFileKey: String? = null,
    val cloudLibrarySettingsVersion: Long = 0L,
    val listTabs: List<LibraryListTab> = emptyList(),
    val availableTypeTabs: List<LibraryTypeTab> = emptyList(),
    val availableSortOptions: List<LibrarySortOption> = emptyList(),
    val selectedListKey: String? = null,
    val selectedTypeTab: LibraryTypeTab? = null,
    val selectedSortOption: LibrarySortOption = LibrarySortOption.DEFAULT,
    val sortSelectionVersion: Long = 0L,
    val providerSortOrder: LibraryProviderOrder? = null,
    val availableGenres: List<FilterOption> = emptyList(),
    val availableYears: List<FilterOption> = emptyList(),
    val selectedGenre: String? = null,
    val selectedYear: String? = null,
    val selectedWatchedFilter: LibraryWatchedFilter = LibraryWatchedFilter.ALL,
    val watchedMovieIds: Set<String> = emptySet(),
    val watchedSeriesIds: Set<String> = emptySet(),
    val isNuvioAccount: Boolean = false,
    val isSourceAvailable: Boolean = false,
    val posterCardWidthDp: Int = 126,
    val posterCardCornerRadiusDp: Int = 12,
    val isLoading: Boolean = true,
    val isSyncing: Boolean = false,
    val errorMessage: String? = null,
    val transientMessage: String? = null,
    val listManagement: TrackingListManagementCapabilities? = null,
    val showManageDialog: Boolean = false,
    val manageSelectedListKey: String? = null,
    val listEditorState: LibraryListEditorState? = null,
    val pendingOperation: Boolean = false,
    val customPosterUrlPattern: String = "",
    val customPosterEnabledScreens: Set<com.nuvio.tv.core.poster.CustomPosterScreen> =
        com.nuvio.tv.core.poster.CustomPosterScreen.ALL
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libraryRepository: LibraryRepository,
    private val cloudLibraryRepository: CloudLibraryRepository,
    private val cloudPlaybackSessionStore: CloudLibraryPlaybackSessionStore,
    private val externalPlaybackTracker: ExternalPlaybackTracker,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val metaRepository: com.nuvio.tv.domain.repository.MetaRepository,
    private val debridSettingsDataStore: DebridSettingsDataStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val libraryPreferences: LibraryPreferences,
    private val authManager: AuthManager,
    private val trackingProviderRegistry: TrackingLibraryProviderRegistry,
    private val watchProgressRepository: com.nuvio.tv.domain.repository.WatchProgressRepository,
    private val watchedSeriesStateHolder: com.nuvio.tv.data.local.WatchedSeriesStateHolder,
    private val profileManager: com.nuvio.tv.core.profile.ProfileManager,
    val posterOptions: com.nuvio.tv.ui.components.posteroptions.PosterOptionsController,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val _watchedMovieIds = MutableStateFlow<Set<String>>(emptySet())
    val watchedMovieIds: StateFlow<Set<String>> = _watchedMovieIds.asStateFlow()
    val watchedSeriesIds: StateFlow<Set<String>> = watchedSeriesStateHolder.fullyWatchedSeriesIds

    private class ListManagementContext(val profileId: Int, val source: LibrarySourceMode)
    private var listManagementContext: ListManagementContext? = null
    private var messageClearJob: Job? = null
    private var cloudRefreshJob: Job? = null
    private var selectedSortOverride: Pair<Int, LibrarySortOption>? = null

    init {
        posterOptions.bind(viewModelScope)
        observeLayoutPreferences()
        observeLibraryData()
        observeProviderSortOrder()
        viewModelScope.launch {
            profileManager.activeProfileId.collect { profileId ->
                if (selectedSortOverride?.first != profileId) selectedSortOverride = null
                onCloseManageLists()
            }
        }
        observeCloudLibrarySettings()
        viewModelScope.launch {
            watchProgressRepository.observeWatchedMovieIds()
                .collect { ids ->
                    _watchedMovieIds.value = ids
                    _uiState.update { current ->
                        if (current.watchedMovieIds == ids) return@update current
                        val updated = current.copy(watchedMovieIds = ids)
                        if (updated.selectedWatchedFilter == LibraryWatchedFilter.ALL) {
                            updated
                        } else {
                            updated.withVisibleItems()
                        }
                    }
                }
        }
        viewModelScope.launch {
            watchedSeriesStateHolder.fullyWatchedSeriesIds
                .collect { ids ->
                    _uiState.update { current ->
                        if (current.watchedSeriesIds == ids) return@update current
                        val updated = current.copy(watchedSeriesIds = ids)
                        if (updated.selectedWatchedFilter == LibraryWatchedFilter.ALL) {
                            updated
                        } else {
                            updated.withVisibleItems()
                        }
                    }
                }
        }
    }

    private val metaPrefetchedIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var metaPrefetchJob: Job? = null

    /**
     * Prefetch meta from addons in background when an item receives focus.
     * Warms the MetaRepository cache so the detail screen loads instantly.
     * Debounced to avoid flooding the network during rapid scrolling.
     */
    fun prefetchMetaOnFocus(id: String, type: String) {
        if (id.isBlank() || id in metaPrefetchedIds) return
        metaPrefetchJob?.cancel()
        metaPrefetchJob = viewModelScope.launch {
            delay(150)
            if (id in metaPrefetchedIds) return@launch
            metaPrefetchedIds.add(id)
            metaRepository.getMetaFromAllAddons(type = type, id = id)
                .first { it !is com.nuvio.tv.core.network.NetworkResult.Loading }
            watchProgressRepository.getAllEpisodeProgress(id.substringBefore(":")).first()
        }
    }

    fun getCachedBackdrop(id: String, type: String): String? {
        return metaRepository.getCachedMeta(type, id)?.backdropUrl
    }

    fun onSelectTypeTab(tab: LibraryTypeTab) {
        _uiState.update { current ->
            val updated = current.copy(selectedTypeTab = tab)
            updated.withVisibleItems()
        }
        viewModelScope.launch {
            libraryPreferences.setLastSelectedType(tab.key)
        }
    }

    fun onSelectListTab(listKey: String) {
        _uiState.update { current ->
            val updated = current.copy(selectedListKey = listKey)
            updated.withVisibleItems()
        }
        viewModelScope.launch {
            libraryPreferences.setLastSelectedList(listKey)
        }
    }

    fun onSelectGenre(key: String?) {
        _uiState.update { current ->
            val updated = current.copy(selectedGenre = key)
            updated.withVisibleItems()
        }
    }

    fun onSelectYear(key: String?) {
        _uiState.update { current ->
            val updated = current.copy(selectedYear = key)
            updated.withVisibleItems()
        }
    }

    fun onSelectWatchedFilter(filter: LibraryWatchedFilter) {
        _uiState.update { current ->
            val updated = current.copy(selectedWatchedFilter = filter)
            updated.withVisibleItems()
        }
    }

    fun onSelectSortOption(option: LibrarySortOption) {
        val profileId = profileManager.activeProfileId.value
        selectedSortOverride = profileId to option
        _uiState.update { current ->
            val nextVersion = if (current.selectedSortOption != option) {
                current.sortSelectionVersion + 1L
            } else {
                current.sortSelectionVersion
            }
            val updated = current.copy(
                selectedSortOption = option,
                sortSelectionVersion = nextVersion
            )
            updated.withVisibleItems()
        }
        viewModelScope.launch {
            if (profileManager.activeProfileId.value == profileId) libraryPreferences.setSortOption(option.key)
        }
    }

    private fun observeProviderSortOrder() {
        viewModelScope.launch {
            combine(profileManager.activeProfileId, uiState) { profileId, state ->
                profileId to Triple(state.sourceMode.takeIf { state.isSourceAvailable },
                    state.selectedListKey, state.selectedSortOption)
            }.distinctUntilChanged().collectLatest { (profileId, selection) ->
                _uiState.update { it.copy(providerSortOrder = null).withVisibleItems() }
                val (source, listKey, sortOption) = selection
                if (source == null || listKey == null) return@collectLatest
                val sorter = source.providerId?.let(trackingProviderRegistry::provider)?.listSorter ?: return@collectLatest
                val order = when (sortOption) {
                    LibrarySortOption.ADDED_DESC, LibrarySortOption.ADDED_ASC ->
                        sorter.observeAddedOrder(listKey, sortOption == LibrarySortOption.ADDED_DESC)
                    LibrarySortOption.RELEASED_DESC, LibrarySortOption.RELEASED_ASC ->
                        sorter.observeReleaseOrder(listKey, sortOption == LibrarySortOption.RELEASED_DESC)
                    else -> return@collectLatest
                }
                try {
                    order.collect { keys ->
                        if (profileManager.activeProfileId.value != profileId) return@collect
                        _uiState.update { current ->
                            if (current.sourceMode != source || current.selectedListKey != listKey ||
                                current.selectedSortOption != sortOption) current else current.copy(
                                providerSortOrder = keys?.let { LibraryProviderOrder(source, listKey, sortOption,
                                    it.withIndex().associate { (index, key) -> key to index }) }
                            ).withVisibleItems()
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    val current = _uiState.value
                    if (profileManager.activeProfileId.value == profileId && current.sourceMode == source &&
                        current.selectedListKey == listKey && current.selectedSortOption == sortOption) {
                        onSelectSortOption(LibrarySortOption.DEFAULT)
                        setError(context.getString(R.string.library_error_sort_failed))
                    }
                }
            }
        }
    }

    fun ensureCloudLibraryLoaded() {
        val current = _uiState.value.cloudLibrary
        if (current.isLoaded || current.isRefreshing) return
        refreshCloudLibrary()
    }

    fun refreshCloudLibrary() {
        val current = _uiState.value.cloudLibrary
        if (current.isRefreshing) return
        cloudRefreshJob = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    cloudLibrary = state.cloudLibrary.copy(
                        isRefreshing = true,
                        providers = state.cloudLibrary.providers.map { provider -> provider.copy(isLoading = true, errorMessage = null) }
                    )
                )
            }
            runCatching {
                cloudLibraryRepository.refresh()
            }.onSuccess { refreshed ->
                _uiState.update { state ->
                    state.copy(cloudLibrary = refreshed).withVisibleCloudItems()
                }
            }.onFailure { error ->
                if (error is CancellationException) return@launch
                setError(error.message ?: context.getString(R.string.cloud_library_play_failed))
                _uiState.update { state ->
                    state.copy(cloudLibrary = state.cloudLibrary.copy(isLoaded = true, isRefreshing = false)).withVisibleCloudItems()
                }
            }
        }
    }

    fun onSelectCloudProvider(providerId: String?) {
        _uiState.update { current ->
            current.copy(selectedCloudProviderId = providerId).withVisibleCloudItems()
        }
    }

    fun onCloudSearchQueryChange(query: String) {
        _uiState.update { current ->
            current.copy(cloudSearchQuery = query).withVisibleCloudItems()
        }
    }

    fun onSelectCloudType(type: CloudLibraryItemType?) {
        _uiState.update { current ->
            current.copy(selectedCloudType = type).withVisibleCloudItems()
        }
    }

    fun onCloudItemHasNoPlayableFiles() {
        setError(context.getString(R.string.cloud_library_no_playable_files))
    }

    fun resolveCloudPlayback(
        item: CloudLibraryItem,
        file: CloudLibraryFile,
        onResolved: (CloudLibraryPlaybackInfo) -> Unit
    ) {
        val resolveKey = "${item.stableKey}:${file.stableKey}"
        if (_uiState.value.resolvingCloudFileKey != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(resolvingCloudFileKey = resolveKey, errorMessage = null) }
            val result = cloudLibraryRepository.resolvePlayback(item, file)
            _uiState.update { it.copy(resolvingCloudFileKey = null) }
            when (result) {
                is CloudLibraryPlaybackResult.Success -> {
                    val playbackContext = CloudLibraryPlaybackContext.create(item, file)
                    if (playbackContext == null) {
                        setError(context.getString(R.string.cloud_library_play_failed))
                        return@launch
                    }
                    val sessionToken = cloudPlaybackSessionStore.create(playbackContext)
                    onResolved(
                        CloudLibraryPlaybackInfo(
                            item = item,
                            file = file,
                            url = result.url,
                            filename = result.filename ?: file.name.takeIf { it.isNotBlank() },
                            videoSizeBytes = result.videoSizeBytes ?: file.sizeBytes,
                            sessionToken = sessionToken,
                            sequenceIndex = playbackContext.currentIndex
                        )
                    )
                }
                CloudLibraryPlaybackResult.MissingCredentials -> {
                    setError(context.getString(R.string.cloud_library_connect_message))
                }
                CloudLibraryPlaybackResult.NotPlayable -> {
                    setError(context.getString(R.string.cloud_library_no_playable_files))
                }
                is CloudLibraryPlaybackResult.Failed -> {
                    setError(result.message ?: context.getString(R.string.cloud_library_play_failed))
                }
            }
        }
    }

    suspend fun launchCloudPlaybackExternally(
        info: CloudLibraryPlaybackInfo,
        activityContext: Context
    ): Boolean {
        val filename = info.filename ?: info.file.name
        val metadata = ExternalPlaybackMetadata(
            contentId = info.item.stableKey,
            contentType = "cloud",
            contentName = info.item.name,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = "${info.item.stableKey}:${info.file.stableKey}",
            season = 1,
            episode = info.sequenceIndex + 1,
            episodeTitle = filename,
            year = null,
            profileId = profileManager.activeProfileId.value
        )
        val launched = runCatching {
            externalPlaybackTracker.launchPlayer(
                metadata = metadata,
                url = info.url,
                title = filename,
                headers = null,
                cloudSessionToken = info.sessionToken,
                context = activityContext
            )
        }.getOrDefault(false)
        if (!launched) setError(context.getString(R.string.cloud_library_play_failed))
        return launched
    }

    suspend fun getPlayerPreference(): PlayerPreference =
        playerSettingsDataStore.playerSettings.first().playerPreference

    fun onRefresh() {
        if (_uiState.value.isSyncing) return
        viewModelScope.launch {
            setTransientMessage(context.getString(R.string.library_syncing_library))
            runCatching {
                libraryRepository.refreshNow()
                setTransientMessage(context.getString(R.string.library_synced))
            }.onFailure { error ->
                setError(error.message ?: context.getString(R.string.library_error_refresh_failed))
            }
        }
    }

    fun onOpenManageLists() {
        val current = _uiState.value
        if (current.listManagement == null || !current.isSourceAvailable) return
        listManagementContext = ListManagementContext(profileManager.activeProfileId.value, current.sourceMode)
        _uiState.update {
            it.copy(
                showManageDialog = true,
                manageSelectedListKey = it.manageSelectedListKey
                    ?: it.listTabs.firstOrNull { tab -> tab.type == LibraryListTab.Type.PERSONAL }?.key
            )
        }
    }

    fun onCloseManageLists() {
        listManagementContext = null
        _uiState.update { it.copy(showManageDialog = false, listEditorState = null, pendingOperation = false, errorMessage = null) }
    }

    fun onSelectManageList(listKey: String) {
        if (_uiState.value.pendingOperation) return
        _uiState.update { it.copy(manageSelectedListKey = listKey) }
    }

    fun onStartCreateList() {
        if (!isListManagementCurrent()) return
        _uiState.update {
            it.copy(listEditorState = LibraryListEditorState(mode = LibraryListEditorState.Mode.CREATE), errorMessage = null)
        }
    }

    fun onStartEditList() {
        if (!isListManagementCurrent()) return
        val selected = selectedManagePersonalList() ?: return
        _uiState.update {
            it.copy(
                listEditorState = LibraryListEditorState(
                    mode = LibraryListEditorState.Mode.EDIT,
                    listId = selected.key,
                    name = selected.title,
                    description = selected.description.orEmpty(),
                    privacy = selected.privacy ?: LibraryListPrivacy.PRIVATE
                ),
                errorMessage = null
            )
        }
    }

    fun onUpdateEditorName(value: String) = updateListEditor { copy(name = value) }

    fun onUpdateEditorDescription(value: String) {
        if (_uiState.value.listManagement?.supportsDescription == true) updateListEditor { copy(description = value) }
    }

    fun onUpdateEditorPrivacy(value: LibraryListPrivacy) {
        if (value in _uiState.value.listManagement?.privacyOptions.orEmpty()) updateListEditor { copy(privacy = value) }
    }

    private fun updateListEditor(update: LibraryListEditorState.() -> LibraryListEditorState) {
        if (!isListManagementCurrent() || _uiState.value.pendingOperation) return
        _uiState.update { current -> current.copy(listEditorState = current.listEditorState?.update()) }
    }

    fun onCancelEditor() {
        _uiState.update { it.copy(listEditorState = null, errorMessage = null) }
    }

    fun onSubmitEditor() {
        val editor = _uiState.value.listEditorState ?: return
        val name = editor.name.trim()
        if (name.isBlank()) {
            setError(context.getString(R.string.library_error_list_name_required))
            return
        }
        val message = if (editor.mode == LibraryListEditorState.Mode.CREATE) R.string.library_list_created else R.string.library_list_updated
        runListOperation(message, R.string.library_error_save_list_failed) { source ->
            val description = editor.description.trim().takeIf { _uiState.value.listManagement?.supportsDescription == true && it.isNotBlank() }
            when (editor.mode) {
                LibraryListEditorState.Mode.CREATE -> libraryRepository.createPersonalList(name, description, editor.privacy, source)
                LibraryListEditorState.Mode.EDIT -> libraryRepository.updatePersonalList(
                    requireNotNull(editor.listId), name, description, editor.privacy, source
                )
            }
        }
    }

    fun onDeleteSelectedList() {
        val key = selectedManagePersonalList()?.key ?: return
        runListOperation(R.string.library_list_deleted, R.string.library_error_delete_list_failed) { source ->
            libraryRepository.deletePersonalList(key, source)
        }
    }

    fun onMoveSelectedListUp() = reorderSelectedList(moveUp = true)

    fun onMoveSelectedListDown() = reorderSelectedList(moveUp = false)

    fun onClearTransientMessage() {
        _uiState.update { it.copy(transientMessage = null) }
    }

    private fun isListManagementCurrent(expected: ListManagementContext? = listManagementContext): Boolean =
        expected != null && expected == listManagementContext && expected.profileId == profileManager.activeProfileId.value &&
            expected.source == _uiState.value.sourceMode && _uiState.value.showManageDialog &&
            _uiState.value.isSourceAvailable && _uiState.value.listManagement != null

    private fun runListOperation(successMessage: Int, errorMessage: Int, action: suspend (LibrarySourceMode) -> Unit) {
        if (!isListManagementCurrent() || _uiState.value.pendingOperation) return
        val operationContext = requireNotNull(listManagementContext)
        _uiState.update { it.copy(pendingOperation = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                if (!isListManagementCurrent(operationContext)) return@launch
                action(operationContext.source)
                if (isListManagementCurrent(operationContext)) {
                    _uiState.update { it.copy(listEditorState = null) }
                    setTransientMessage(context.getString(successMessage))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (isListManagementCurrent(operationContext)) setError(error.message ?: context.getString(errorMessage))
            } finally {
                if (operationContext == listManagementContext) _uiState.update { it.copy(pendingOperation = false) }
            }
        }
    }

    private fun observeLibraryData() {
        val selectedSourceAvailable = libraryRepository.sourceMode.flatMapLatest { sourceMode ->
            sourceMode.providerId
                ?.let { providerId -> trackingProviderRegistry.provider(providerId)?.isAuthenticated }
                ?: flowOf(true)
        }
        viewModelScope.launch {
            combine(
                libraryRepository.sourceMode,
                libraryRepository.isSyncing,
                libraryRepository.libraryItems,
                libraryRepository.listTabs,
                libraryPreferences.sortOption,
                authManager.authState,
                selectedSourceAvailable,
                libraryPreferences.lastSelectedList,
                libraryPreferences.lastSelectedType
            ) { args ->
                val sourceMode = args[0] as LibrarySourceMode
                val isSyncing = args[1] as Boolean
                @Suppress("UNCHECKED_CAST")
                val items = args[2] as List<LibraryEntry>
                @Suppress("UNCHECKED_CAST")
                val listTabs = args[3] as List<LibraryListTab>
                val persistedSortKey = args[4] as String?
                val authState = args[5] as AuthState
                val isSourceAvailable = args[6] as Boolean
                val persistedListKey = args[7] as String?
                val persistedTypeKey = args[8] as String?
                DataBundle(
                    sourceMode = sourceMode,
                    isSyncing = isSyncing,
                    items = items,
                    listTabs = listTabs,
                    persistedSortKey = persistedSortKey,
                    authState = authState,
                    isSourceAvailable = isSourceAvailable,
                    persistedListKey = persistedListKey,
                    persistedTypeKey = persistedTypeKey
                )
            }.collectLatest { bundle ->
                val (sourceMode, isSyncing, items, listTabs, persistedSortKey, authState, isSourceAvailable, persistedListKey, persistedTypeKey) = bundle
                if (_uiState.value.sourceMode != sourceMode || !isSourceAvailable) onCloseManageLists()
                _uiState.update { current ->
                    val nextSelectedList = when {
                        isSourceAvailable -> {
                            current.selectedListKey
                                ?.takeIf { key -> listTabs.any { it.key == key } }
                                ?: persistedListKey?.takeIf { key -> listTabs.any { it.key == key } }
                                ?: listTabs.firstOrNull()?.key
                        }
                        else -> null
                    }

                    val nextManageSelected = current.manageSelectedListKey
                        ?.takeIf { key ->
                            listTabs.any { tab ->
                                tab.key == key && tab.type == LibraryListTab.Type.PERSONAL
                            }
                        }
                        ?: listTabs.firstOrNull { it.type == LibraryListTab.Type.PERSONAL }?.key

                    val nextSelectedType = current.selectedTypeTab
                        ?: persistedTypeKey?.let { key -> LibraryTypeTab(key = key, label = "") }
                        ?: LibraryTypeTab.All.copy(label = context.getString(R.string.library_type_all))
                    val sortOptions = if (sourceMode == LibrarySourceMode.MDBLIST && isSourceAvailable) {
                        LibrarySortOption.MdbListOptions
                    } else if (sourceMode.providerId != null && isSourceAvailable) {
                        LibrarySortOption.TrackingOptions
                    } else {
                        LibrarySortOption.LocalOptions
                    }
                    val modeDefault = if (sourceMode.providerId != null && isSourceAvailable) LibrarySortOption.DEFAULT else LibrarySortOption.ADDED_DESC
                    val persistedSort = persistedSortKey?.let { key ->
                        LibrarySortOption.entries.find { it.key == key }
                    }
                    val sessionSort = selectedSortOverride?.takeIf { it.first == profileManager.activeProfileId.value }?.second
                    val nextSelectedSort = (sessionSort ?: persistedSort ?: current.selectedSortOption)
                        .takeIf { it in sortOptions }
                        ?: modeDefault

                    val isNuvioAccount = sourceMode == LibrarySourceMode.LOCAL && authState is AuthState.FullAccount

                    val updated = current.copy(
                        sourceMode = sourceMode,
                        listManagement = sourceMode.providerId?.let(trackingProviderRegistry::provider)?.listManager?.capabilities,
                        allItems = items,
                        listTabs = listTabs,
                        availableSortOptions = sortOptions,
                        selectedTypeTab = nextSelectedType,
                        selectedListKey = nextSelectedList,
                        selectedSortOption = nextSelectedSort,
                        manageSelectedListKey = nextManageSelected,
                        isNuvioAccount = isNuvioAccount,
                        isSourceAvailable = isSourceAvailable,
                        isSyncing = isSyncing,
                        isLoading = isSyncing && items.isEmpty()
                    )
                    updated.withVisibleItems().withVisibleCloudItems()
                }
            }
        }
    }

    private fun observeLayoutPreferences() {
        viewModelScope.launch {
            combine(
                layoutPreferenceDataStore.posterCardWidthDp,
                layoutPreferenceDataStore.posterCardCornerRadiusDp
            ) { widthDp, cornerRadiusDp ->
                widthDp to cornerRadiusDp
            }.collectLatest { (widthDp, cornerRadiusDp) ->
                _uiState.update { current ->
                    if (current.posterCardWidthDp == widthDp &&
                        current.posterCardCornerRadiusDp == cornerRadiusDp
                    ) {
                        current
                    } else {
                        current.copy(
                            posterCardWidthDp = widthDp,
                            posterCardCornerRadiusDp = cornerRadiusDp
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.customPosterUrlPattern
                .distinctUntilChanged()
                .collectLatest { pattern ->
                    _uiState.update { current ->
                        if (current.customPosterUrlPattern == pattern) current
                        else current.copy(customPosterUrlPattern = pattern).withVisibleItems()
                    }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.customPosterEnabledScreens
                .distinctUntilChanged()
                .collectLatest { screens ->
                    _uiState.update { current ->
                        if (current.customPosterEnabledScreens == screens) current
                        else current.copy(customPosterEnabledScreens = screens).withVisibleItems()
                    }
                }
        }
    }

    private fun observeCloudLibrarySettings() {
        viewModelScope.launch {
            debridSettingsDataStore.settings
                .map { settings ->
                    CloudLibrarySettingsSnapshot(
                        enabled = settings.cloudLibraryEnabled,
                        connectionKeys = DebridProviders.configuredServices(settings)
                            .filter { credential -> credential.provider.supports(DebridProviderCapability.CloudLibrary) }
                            .map { credential -> "${credential.provider.id}:${credential.apiKey}" }
                    )
                }
                .distinctUntilChanged()
                .collectLatest { snapshot ->
                    if (!snapshot.enabled) {
                        cloudRefreshJob?.cancel()
                        _uiState.update { state ->
                            state.copy(
                                cloudLibrary = CloudLibraryUiState(isLoaded = true, isEnabled = false),
                                visibleCloudItems = emptyList(),
                                availableCloudProviders = emptyList(),
                                availableCloudTypes = emptyList(),
                                selectedCloudProviderId = null,
                                selectedCloudType = null,
                                resolvingCloudFileKey = null,
                                cloudLibrarySettingsVersion = state.cloudLibrarySettingsVersion + 1L
                            )
                        }
                    } else if (snapshot.connectionKeys.isEmpty()) {
                        cloudRefreshJob?.cancel()
                        _uiState.update { state ->
                            state.copy(
                                cloudLibrary = CloudLibraryUiState(isLoaded = true, isEnabled = true),
                                visibleCloudItems = emptyList(),
                                availableCloudProviders = emptyList(),
                                availableCloudTypes = emptyList(),
                                selectedCloudProviderId = null,
                                selectedCloudType = null,
                                resolvingCloudFileKey = null,
                                cloudLibrarySettingsVersion = state.cloudLibrarySettingsVersion + 1L
                            )
                        }
                    } else {
                        cloudRefreshJob?.cancel()
                        _uiState.update { state ->
                            state.copy(
                                cloudLibrary = CloudLibraryUiState(isLoaded = false, isEnabled = true),
                                visibleCloudItems = emptyList(),
                                availableCloudProviders = emptyList(),
                                availableCloudTypes = emptyList(),
                                selectedCloudProviderId = null,
                                selectedCloudType = null,
                                resolvingCloudFileKey = null,
                                cloudLibrarySettingsVersion = state.cloudLibrarySettingsVersion + 1L
                            )
                        }
                    }
                }
        }
    }

    private data class DataBundle(
        val sourceMode: LibrarySourceMode,
        val isSyncing: Boolean,
        val items: List<LibraryEntry>,
        val listTabs: List<LibraryListTab>,
        val persistedSortKey: String?,
        val authState: AuthState,
        val isSourceAvailable: Boolean,
        val persistedListKey: String? = null,
        val persistedTypeKey: String? = null
    )

    private data class CloudLibrarySettingsSnapshot(
        val enabled: Boolean,
        val connectionKeys: List<String>
    )

    private fun reorderSelectedList(moveUp: Boolean) {
        val state = _uiState.value
        if (state.listManagement?.supportsReordering != true) return
        val personalTabs = state.listTabs.filter { it.type == LibraryListTab.Type.PERSONAL }
        val selectedIndex = personalTabs.indexOfFirst { it.key == state.manageSelectedListKey }
        if (selectedIndex < 0) return
        val targetIndex = if (moveUp) selectedIndex - 1 else selectedIndex + 1
        if (targetIndex !in personalTabs.indices) return
        val reordered = personalTabs.toMutableList().apply { add(targetIndex, removeAt(selectedIndex)) }
        runListOperation(R.string.library_list_order_updated, R.string.library_error_reorder_lists_failed) { source ->
            libraryRepository.reorderPersonalLists(reordered.map { it.key }, source)
        }
    }

    private fun selectedManagePersonalList(): LibraryListTab? {
        val state = _uiState.value
        val selectedKey = state.manageSelectedListKey ?: return null
        return state.listTabs.firstOrNull { it.key == selectedKey && it.type == LibraryListTab.Type.PERSONAL }
    }

    private fun setError(message: String) {
        _uiState.update { it.copy(errorMessage = message, transientMessage = message) }
        messageClearJob?.cancel()
        messageClearJob = viewModelScope.launch {
            delay(2800)
            _uiState.update { it.copy(transientMessage = null) }
        }
    }

    private fun setTransientMessage(message: String) {
        _uiState.update { it.copy(transientMessage = message, errorMessage = null) }
        messageClearJob?.cancel()
        messageClearJob = viewModelScope.launch {
            delay(2200)
            _uiState.update { it.copy(transientMessage = null) }
        }
    }

    private fun prettifyTypeLabel(key: String): String {
        return key
            .replace('_', ' ')
            .replace('-', ' ')
            .split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { token ->
                token.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
            .ifBlank { context.getString(R.string.type_unknown) }
    }

    private fun LibraryEntry.extractYear(): String? {
        val info = releaseInfo ?: return null
        if (info.length == 4 &&
            ((info[0] == '1' && info[1] == '9') || (info[0] == '2' && info[1] == '0')) &&
            info[2] in '0'..'9' &&
            info[3] in '0'..'9'
        ) {
            return info
        }
        return YEAR_REGEX.find(info)?.value
    }

    private fun LibraryUiState.withVisibleItems(): LibraryUiState {
        val listFiltered = if (sourceMode.providerId != null || selectedListKey != null) {
            val listKey = selectedListKey ?: ""
            allItems.filter { entry -> entry.listKeys.contains(listKey) }
        } else {
            allItems
        }

        val selectedTypeKey = selectedTypeTab?.key
        val filterByType = selectedTypeKey != null && selectedTypeKey != LibraryTypeTab.ALL_KEY
        val providerOrder = providerSortOrder?.takeIf {
            it.source == sourceMode && it.listKey == selectedListKey && it.sortOption == selectedSortOption
        }?.comparator()
        val needsReleaseYearSort = providerOrder == null &&
            (selectedSortOption == LibrarySortOption.RELEASED_DESC ||
                selectedSortOption == LibrarySortOption.RELEASED_ASC)

        // Each facet ignores its own filter. Cache years for the local release sort.
        val watchedFiltered = ArrayList<LibraryEntry>(listFiltered.size)
        val watchedFilteredWithYear = if (needsReleaseYearSort) {
            ArrayList<Pair<LibraryEntry, String?>>(listFiltered.size)
        } else {
            null
        }
        val itemsForTypeCounts = ArrayList<LibraryEntry>(listFiltered.size)
        val genreCounts = mutableMapOf<String, Int>()
        val yearCounts = mutableMapOf<String, Int>()

        listFiltered.forEach { entry ->
            val typeMatches = !filterByType ||
                (entry.mediaCategory ?: entry.type).trim().lowercase(Locale.ROOT) == selectedTypeKey
            val genreMatches = selectedGenre == null ||
                entry.genres.any { it.equals(selectedGenre, ignoreCase = true) }
            if (!typeMatches && !genreMatches) return@forEach
            val year = if (selectedYear != null || (typeMatches && genreMatches)) entry.extractYear() else null
            val yearMatches = selectedYear == null || year == selectedYear

            if (genreMatches && yearMatches) {
                itemsForTypeCounts.add(entry)
            }

            if (typeMatches) {
                if (yearMatches) {
                    entry.genres.forEach { genre ->
                        val normalized = genre.trim()
                        if (normalized.isNotBlank()) {
                            genreCounts[normalized] = (genreCounts[normalized] ?: 0) + 1
                        }
                    }
                }
                if (genreMatches && year != null) {
                    yearCounts[year] = (yearCounts[year] ?: 0) + 1
                }
                if (genreMatches && yearMatches) {
                    val watchedMatches = when (selectedWatchedFilter) {
                        LibraryWatchedFilter.ALL -> true
                        LibraryWatchedFilter.WATCHED -> {
                            if (entry.type.equals("movie", ignoreCase = true)) {
                                watchedMovieIds.contains(entry.id)
                            } else {
                                watchedSeriesIds.contains(entry.id)
                            }
                        }
                        LibraryWatchedFilter.UNWATCHED -> {
                            if (entry.type.equals("movie", ignoreCase = true)) {
                                !watchedMovieIds.contains(entry.id)
                            } else {
                                !watchedSeriesIds.contains(entry.id)
                            }
                        }
                    }
                    if (watchedMatches) {
                        if (watchedFilteredWithYear != null) {
                            watchedFilteredWithYear.add(entry to year)
                        } else {
                            watchedFiltered.add(entry)
                        }
                    }
                }
            }
        }

        val genreOptions = genreCounts.entries
            .sortedBy { it.key.lowercase(Locale.ROOT) }
            .map { (genre, count) -> FilterOption(key = genre, label = genre, count = count) }

        val yearOptions = yearCounts.entries
            .sortedByDescending { it.key }
            .map { (year, count) -> FilterOption(key = year, label = year, count = count) }

        val sorted = when (selectedSortOption) {
            LibrarySortOption.DEFAULT -> when {
                sourceMode.providerId != null -> watchedFiltered.sortedWith(
                    compareBy<LibraryEntry> { it.listRanks[selectedListKey] ?: it.traktRank ?: Int.MAX_VALUE }
                        .thenByDescending { it.listedAt }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.ifBlank { it.id } }
                        .thenBy { it.id }
                )
                else -> watchedFiltered
            }
            LibrarySortOption.ADDED_DESC -> watchedFiltered.sortedWith(
                providerOrder ?: compareByDescending<LibraryEntry> { it.listedAt }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.ifBlank { it.id } }
                    .thenBy { it.id }
            )
            LibrarySortOption.ADDED_ASC -> watchedFiltered.sortedWith(
                providerOrder ?: compareBy<LibraryEntry> { it.listedAt }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.ifBlank { it.id } }
                    .thenBy { it.id }
            )
            LibrarySortOption.RELEASED_DESC, LibrarySortOption.RELEASED_ASC -> {
                if (watchedFilteredWithYear == null) {
                    watchedFiltered.sortWith(checkNotNull(providerOrder))
                } else {
                    val byYear = if (selectedSortOption == LibrarySortOption.RELEASED_DESC) {
                        compareByDescending<Pair<LibraryEntry, String?>> { it.second }
                    } else {
                        compareBy<Pair<LibraryEntry, String?>, String?>(nullsLast()) { it.second }
                    }
                    watchedFilteredWithYear.sortWith(
                        byYear.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name.ifBlank { it.first.id } }
                            .thenBy { it.first.id }
                    )
                    watchedFilteredWithYear.mapTo(watchedFiltered) { it.first }
                }
                watchedFiltered
            }
            LibrarySortOption.TITLE_ASC -> watchedFiltered
                .map { entry -> entry to titleSortKey(entry.name.ifBlank { entry.id }) }
                .sortedWith(
                    compareBy<Pair<LibraryEntry, String>> { it.second }
                        .thenBy { it.first.id }
                )
                .map { it.first }
            LibrarySortOption.TITLE_DESC -> watchedFiltered
                .map { entry -> entry to titleSortKey(entry.name.ifBlank { entry.id }) }
                .sortedWith(
                    compareByDescending<Pair<LibraryEntry, String>> { it.second }
                        .thenBy { it.first.id }
                )
                .map { it.first }
        }

        // Rebuild type tabs with counts
        val typeTabsWithCounts = buildTypeTabsWithCounts(listFiltered, itemsForTypeCounts)

        // Validate selections — clear if no longer valid
        val validGenre = selectedGenre?.takeIf { g -> genreOptions.any { it.key.equals(g, ignoreCase = true) } }
        val validYear = selectedYear?.takeIf { y -> yearOptions.any { it.key == y } }

        return copy(
            visibleItems = sorted.withCustomPosterUrls(
                com.nuvio.tv.core.poster.patternForScreen(customPosterUrlPattern, com.nuvio.tv.core.poster.CustomPosterScreen.LIBRARY, customPosterEnabledScreens)
            ),
            availableTypeTabs = typeTabsWithCounts,
            availableGenres = genreOptions,
            availableYears = yearOptions,
            selectedGenre = validGenre,
            selectedYear = validYear
        )
    }

    private fun LibraryUiState.withVisibleCloudItems(): LibraryUiState {
        val allCloudItems = cloudLibrary.items
        val providerFiltered = if (selectedCloudProviderId != null) {
            allCloudItems.filter { it.providerId == selectedCloudProviderId }
        } else {
            allCloudItems
        }
        val typeFiltered = if (selectedCloudType != null) {
            providerFiltered.filter { it.type == selectedCloudType }
        } else {
            providerFiltered
        }
        // Matches the item name or any of its file names, so a release title or a filename both work.
        val query = cloudSearchQuery.trim()
        val visible = if (query.isEmpty()) {
            typeFiltered
        } else {
            typeFiltered.filter { item ->
                item.name.contains(query, ignoreCase = true) ||
                    item.files.any { file -> file.name.contains(query, ignoreCase = true) }
            }
        }
        val providerCounts = allCloudItems
            .groupBy { it.providerId to it.providerName }
            .map { (provider, items) -> FilterOption(key = provider.first, label = provider.second, count = items.size) }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        val typeCounts = providerFiltered
            .groupBy { it.type }
            .map { (type, items) -> FilterOption(key = type.name, label = cloudTypeLabel(type), count = items.size) }
            .sortedBy { option -> CloudLibraryItemType.valueOf(option.key).ordinal }
        val validProvider = selectedCloudProviderId?.takeIf { providerId -> providerCounts.any { it.key == providerId } }
        val validType = selectedCloudType?.takeIf { type -> typeCounts.any { it.key == type.name } }
        return copy(
            visibleCloudItems = visible,
            availableCloudProviders = providerCounts,
            availableCloudTypes = typeCounts,
            selectedCloudProviderId = validProvider,
            selectedCloudType = validType
        )
    }

    private fun cloudTypeLabel(type: CloudLibraryItemType): String =
        when (type) {
            CloudLibraryItemType.Torrent -> context.getString(R.string.cloud_library_type_torrents)
            CloudLibraryItemType.Usenet -> context.getString(R.string.cloud_library_type_usenet)
            CloudLibraryItemType.WebDownload -> context.getString(R.string.cloud_library_type_web)
            CloudLibraryItemType.File -> context.getString(R.string.cloud_library_type_files)
        }

    private fun buildTypeTabsWithCounts(
        allTypeItems: List<LibraryEntry>,
        filteredItems: List<LibraryEntry>
    ): List<LibraryTypeTab> {
        val byKey = linkedMapOf<String, String>()
        allTypeItems.forEach { entry ->
            // Use mediaCategory (e.g. "anime") as the display type when present,
            // so anime shows as a separate filter from movies/series.
            val key = (entry.mediaCategory ?: entry.type).trim().ifBlank { "unknown" }.lowercase(Locale.ROOT)
            if (!byKey.containsKey(key)) {
                byKey[key] = prettifyTypeLabel(key)
            }
        }
        val countByType = mutableMapOf<String, Int>()
        filteredItems.forEach { entry ->
            val key = (entry.mediaCategory ?: entry.type).trim().ifBlank { "unknown" }.lowercase(Locale.ROOT)
            countByType[key] = (countByType[key] ?: 0) + 1
        }
        val allCount = filteredItems.size
        val allTab = LibraryTypeTab(key = LibraryTypeTab.ALL_KEY, label = "${context.getString(R.string.library_type_all)} ($allCount)")
        // Stable order: movies, series/tv/show, anime, then anything else alphabetically.
        val sortedKeys = byKey.keys.sortedWith(compareBy { key ->
            val idx = TYPE_TAB_ORDER.indexOf(key)
            if (idx >= 0) idx else TYPE_TAB_ORDER.size
        })
        return listOf(allTab) + sortedKeys.map { key ->
            LibraryTypeTab(key = key, label = "${byKey[key]} (${countByType[key] ?: 0})")
        }
    }
}

// Strip leading English articles ("The", "A", "An") when sorting by title, so
// "The Walking Dead" sorts under W and not T. Matches how streaming services
// and most media libraries order titles alphabetically.
private val LEADING_ARTICLE_REGEX = Regex("^(the|an|a)\\s+", RegexOption.IGNORE_CASE)

private fun titleSortKey(title: String): String =
    title.trim().replace(LEADING_ARTICLE_REGEX, "").lowercase(Locale.ROOT)
