package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.LibrarySyncService
import com.nuvio.tv.core.tracking.LibraryMembershipLookup
import com.nuvio.tv.core.tracking.TrackingListManager
import com.nuvio.tv.core.tracking.TrackingLibraryProviderRegistry
import com.nuvio.tv.core.tracking.TrackingMembershipApplyResult
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.LOCAL_LIBRARY_ALL_KEY
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.localLibraryListTabs
import com.nuvio.tv.core.tracking.localLibraryMembership
import com.nuvio.tv.core.tracking.localLibraryStatusKey
import com.nuvio.tv.core.tracking.localLibraryStatusTabs
import com.nuvio.tv.core.tracking.selectedLocalLibraryStatus
import com.nuvio.tv.core.tracking.TrackingMembershipMutationException
import com.nuvio.tv.core.tracking.dispatchTrackingMembershipChanges
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.effectiveLibrarySourceMode
import com.nuvio.tv.core.tracking.providerId
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.LibraryStatusChange
import com.nuvio.tv.domain.model.LibraryStatusRules
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import com.nuvio.tv.domain.model.SavedLibraryItem
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.repository.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRepositoryImpl @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val libraryPreferences: LibraryPreferences,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    private val librarySyncService: LibrarySyncService,
    private val authManager: AuthManager,
    private val metaRepository: MetaRepository,
    private val trackingProviders: TrackingLibraryProviderRegistry,
    private val profileManager: ProfileManager,
    private val addonEventDispatcher: AddonEventDispatcher,
    private val watchProgressPreferences: WatchProgressPreferences,
    private val watchedItemsPreferences: WatchedItemsPreferences,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
) : LibraryRepository {

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hydratedLogoIds = mutableSetOf<String>()
    private var syncJob: Job? = null
    private val _isSyncingFromRemote = MutableStateFlow(false)
    var isSyncingFromRemote: Boolean
        get() = _isSyncingFromRemote.value
        set(value) { _isSyncingFromRemote.value = value }
    @Volatile
    var hasCompletedInitialPull = false

    private fun triggerRemoteSync(profileId: Int) {
        if (!hasCompletedInitialPull) return
        if (!authManager.isAuthenticated) return
        syncJob?.cancel()
        syncJob = syncScope.launch {
            delay(500)
            librarySyncService.pushToRemote(profileId)
        }
    }

    private val providerConnections = combine(
        trackingProviders.providers().map { provider ->
            provider.isAuthenticated.map { authenticated -> provider.providerId to authenticated }
        }
    ) { states -> states.toMap() }

    override val sourceMode: Flow<LibrarySourceMode> = combine(
        traktSettingsDataStore.librarySourceMode,
        providerConnections
    ) { mode, connections ->
        effectiveLibrarySourceMode(mode) { providerId -> connections[providerId] == true }
    }.distinctUntilChanged()

    override val isSyncing: Flow<Boolean> = sourceMode
        .flatMapLatest { mode ->
            mode.providerId
                ?.let(trackingProviders::provider)
                ?.isRefreshing
                ?: _isSyncingFromRemote
        }
        .distinctUntilChanged()

    override val libraryItems: Flow<List<LibraryEntry>> = sourceMode
        .flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                provider.items
            } else {
                libraryPreferences.libraryItems.map { items ->
                    items.map { saved ->
                        LibraryEntry(
                            id = saved.id,
                            type = saved.type,
                            name = saved.name,
                            poster = saved.poster,
                            posterShape = saved.posterShape,
                            background = saved.background,
                            logo = saved.logo,
                            description = saved.description,
                            releaseInfo = saved.releaseInfo,
                            imdbRating = saved.imdbRating,
                            genres = saved.genres,
                            addonBaseUrl = saved.addonBaseUrl,
                            listKeys = setOf(LOCAL_LIBRARY_ALL_KEY, localLibraryStatusKey(saved.effectiveStatus)),
                            listedAt = saved.addedAt,
                            rawPosterUrl = saved.poster
                        )
                    }
                }
            }
        }
        .distinctUntilChanged()

    override val listTabs: Flow<List<LibraryListTab>> = sourceMode
        .flatMapLatest { mode ->
            if (mode == LibrarySourceMode.LOCAL) {
                flowOf(localLibraryListTabs)
            } else {
                mode.providerId
                    ?.let(trackingProviders::provider)
                    ?.tabs
                    ?: flowOf(emptyList())
            }
        }
        .distinctUntilChanged()

    override val membershipListTabs: Flow<List<LibraryListTab>> = combine(
        trackingProviders.providers().map { provider ->
            provider.isAuthenticated.flatMapLatest { authenticated ->
                if (authenticated) provider.tabs else flowOf(emptyList())
            }
        }
    ) { tabs -> localLibraryStatusTabs + tabs.flatMap { it } }
        .distinctUntilChanged()

    override val membershipLookup: Flow<LibraryMembershipLookup> = sourceMode
        .flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            provider?.observeMembershipLookup()
                ?: libraryPreferences.libraryItems.map { items ->
                    val keys = items.mapTo(HashSet()) { item -> item.type.lowercase() to item.id }
                    LibraryMembershipLookup { itemId, itemType -> (itemType.lowercase() to itemId) in keys }
                }
        }

    override fun isInLibrary(itemId: String, itemType: String): Flow<Boolean> {
        return sourceMode.flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                provider.observeMembership(itemId, itemType)
                    .map { memberships -> memberships.isNotEmpty() }
            } else {
                libraryPreferences.isInLibrary(itemId = itemId, itemType = itemType)
            }
        }.distinctUntilChanged()
    }

    override fun isInWatchlist(itemId: String, itemType: String): Flow<Boolean> {
        return sourceMode.flatMapLatest { mode ->
            val provider = mode.providerId?.let(trackingProviders::provider)
            if (provider != null) {
                combine(
                    provider.observeMembership(itemId, itemType),
                    provider.tabs
                ) { memberships, tabs ->
                    tabs.any { tab ->
                        tab.type == LibraryListTab.Type.WATCHLIST && tab.key in memberships
                    }
                }
            } else {
                libraryPreferences.isInLibrary(itemId = itemId, itemType = itemType)
            }
        }.distinctUntilChanged()
    }

    override suspend fun toggleDefault(
        item: LibraryEntryInput,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult = withAddonLibraryEvent(item) {
        toggleDefaultInternal(item, confirmedRemovalProviders)
    }

    private suspend fun toggleDefaultInternal(
        item: LibraryEntryInput,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult {
        val provider = sourceMode.first().providerId?.let(trackingProviders::provider)
        if (provider != null) {
            if (item.isServerItem) throw IllegalStateException(appContext.getString(R.string.library_server_title_unsupported))
            val currentMembership = provider.getMembershipSnapshot(item).listMembership
            val changes = ListMembershipChanges(
                provider.toggledDefaultMembership(currentMembership)
            )
            val confirmation = provider.membershipRemovalConfirmation(item, changes)
                ?.takeUnless { required ->
                    required.providerId in confirmedRemovalProviders
                }
            if (confirmation != null) {
                return TrackingMembershipApplyResult(listOf(confirmation))
            }
            provider.applyMembershipChanges(
                item = item,
                changes = changes,
                destructiveRemovalConfirmed = provider.providerId in confirmedRemovalProviders
            )
            return TrackingMembershipApplyResult()
        }

        val profileId = profileManager.activeProfileId.value
        val isInLocal = libraryPreferences.containsItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )
        val addedStatus = if (isInLocal) {
            libraryPreferences.removeItem(
                itemId = item.itemId,
                itemType = item.itemType,
                profileId = profileId
            )
            null
        } else {
            val savedItem = item.toSavedLibraryItem()
            initialStatus(savedItem, profileId).also { status ->
                libraryPreferences.addItem(
                    item = savedItem.copy(status = status),
                    profileId = profileId
                )
            }
        }
        triggerRemoteSync(profileId)
        return TrackingMembershipApplyResult(addedStatus = addedStatus)
    }

    private suspend fun initialStatus(item: SavedLibraryItem, profileId: Int): TrackingListStatus =
        LibraryStatusRules.initialStatus(
            item = item,
            progress = watchProgressPreferences.observeAllProgress(profileId).first(),
            watched = watchedItemsPreferences.getAllItems(profileId),
            fullyWatchedSeriesIds = watchedSeriesStateHolder.fullyWatchedSeriesIds.value
        )

    override suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        val profileId = profileManager.activeProfileId.value
        val localItem = libraryPreferences.getItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )

        val membership = mutableMapOf<String, Boolean>()
        membership.putAll(localLibraryMembership(localItem?.effectiveStatus))

        if (!item.isServerItem) {
            trackingProviders.providers().forEach { provider ->
                if (provider.isAuthenticated.first()) {
                    membership.putAll(provider.getMembershipSnapshot(item).listMembership)
                }
            }
        }

        return ListMembershipSnapshot(listMembership = membership)
    }

    override suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult = withAddonLibraryEvent(item) {
        applyMembershipChangesInternal(item, changes, confirmedRemovalProviders)
    }

    private suspend inline fun withAddonLibraryEvent(
        item: LibraryEntryInput,
        mutation: () -> TrackingMembershipApplyResult
    ): TrackingMembershipApplyResult {
        if (!addonEventDispatcher.hasEnabledAddonFor(ADDON_LIBRARY_RESOURCE)) return mutation()
        val wasInLibrary = isInLibrary(item.itemId, item.itemType).first()
        val result = mutation()
        if (result.requiresRemovalConfirmation) return result
        val isInLibraryNow = isInLibrary(item.itemId, item.itemType).first()
        if (wasInLibrary != isInLibraryNow) {
            addonEventDispatcher.library(
                type = item.itemType,
                id = item.itemId,
                action = if (isInLibraryNow) AddonLibraryAction.LIBRARY_ADD else AddonLibraryAction.LIBRARY_REMOVE
            )
        }
        return result
    }

    private suspend fun applyMembershipChangesInternal(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        confirmedRemovalProviders: Set<TrackingProviderId>
    ): TrackingMembershipApplyResult {
        val desired = changes.desiredMembership
        val requestedChanges = trackingProviders.providers().mapNotNull { provider ->
            if (!provider.isAuthenticated.first()) return@mapNotNull null
            desired.filterKeys(provider::recognizesListKey)
                .takeIf { providerMembership -> providerMembership.isNotEmpty() }
                ?.let { provider to ListMembershipChanges(it) }
        }
        if (item.isServerItem && requestedChanges.any { (_, change) -> change.desiredMembership.values.any { it } }) {
            throw IllegalStateException(appContext.getString(R.string.library_server_title_unsupported))
        }
        val providerChanges = if (item.isServerItem) emptyList() else requestedChanges
        val requiredConfirmations = providerChanges.mapNotNull { (provider, providerChange) ->
            provider.membershipRemovalConfirmation(item, providerChange)
                ?.takeUnless { confirmation -> confirmation.providerId in confirmedRemovalProviders }
        }
        if (requiredConfirmations.isNotEmpty()) {
            return TrackingMembershipApplyResult(requiredConfirmations)
        }

        if (localLibraryStatusTabs.any { tab -> tab.key in desired }) {
            applyLocalStatus(item, selectedLocalLibraryStatus(desired))
        }

        val failures = dispatchTrackingMembershipChanges(
            item = item,
            providerChanges = providerChanges,
            confirmedRemovalProviders = confirmedRemovalProviders
        )
        if (failures.isNotEmpty()) {
            throw TrackingMembershipMutationException(failures)
        }
        return TrackingMembershipApplyResult()
    }

    private suspend fun applyLocalStatus(item: LibraryEntryInput, status: TrackingListStatus?) {
        val profileId = profileManager.activeProfileId.value
        val existing = libraryPreferences.getItem(
            itemId = item.itemId,
            itemType = item.itemType,
            profileId = profileId
        )
        val changed = when {
            status == null && existing != null -> {
                libraryPreferences.removeItem(item.itemId, item.itemType, profileId)
                true
            }
            status == null -> false
            existing == null -> {
                libraryPreferences.addItem(item.toSavedLibraryItem().copy(status = status), profileId)
                true
            }
            else -> libraryPreferences.setItemStatus(item.itemId, item.itemType, status, profileId)
        }
        if (changed) triggerRemoteSync(profileId)
    }

    override suspend fun applyAutomaticStatusChanges(profileId: Int, changes: List<LibraryStatusChange>) {
        if (libraryPreferences.applyStatusChanges(changes, profileId)) triggerRemoteSync(profileId)
    }

    override suspend fun createPersonalList(name: String, description: String?, privacy: LibraryListPrivacy, source: LibrarySourceMode) {
        selectedListManager(source).createList(name, description, privacy)
    }

    override suspend fun updatePersonalList(
        listId: String,
        name: String,
        description: String?,
        privacy: LibraryListPrivacy,
        source: LibrarySourceMode
    ) {
        selectedListManager(source, listOf(listId)).updateList(listId, name, description, privacy)
    }

    override suspend fun deletePersonalList(listId: String, source: LibrarySourceMode) {
        selectedListManager(source, listOf(listId)).deleteList(listId)
    }

    override suspend fun reorderPersonalLists(orderedListIds: List<String>, source: LibrarySourceMode) {
        selectedListManager(source, orderedListIds).reorderLists(orderedListIds)
    }

    private suspend fun selectedListManager(
        source: LibrarySourceMode,
        keys: List<String> = emptyList()
    ): TrackingListManager {
        val profileId = profileManager.activeProfileId.value
        check(sourceMode.first() == source) { "Library source changed" }
        val provider = source.providerId?.let(trackingProviders::provider)
            ?: throw IllegalStateException("This library does not support list management")
        check(provider.isAuthenticated.first()) { "Connect the library account first" }
        require(keys.all(provider::recognizesListKey)) { "Invalid list for the library provider" }
        check(profileManager.activeProfileId.value == profileId) { "Profile changed" }
        return provider.listManager ?: throw IllegalStateException("This provider does not support list management")
    }

    override suspend fun refreshNow() {
        sourceMode.first().providerId
            ?.let(trackingProviders::provider)
            ?.refresh(TrackingRefreshIntent.USER_INITIATED)
    }


    private fun LibraryEntryInput.toSavedLibraryItem(): SavedLibraryItem {
        return SavedLibraryItem(
            id = itemId,
            type = itemType,
            name = title,
            poster = poster,
            posterShape = posterShape,
            background = background,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres,
            addonBaseUrl = addonBaseUrl,
            logo = logo
        )
    }

    private suspend fun hydrateLibraryLogos(items: List<LibraryEntry>) {
        items.take(20).forEach { entry ->
            hydratedLogoIds.add(entry.id)
            runCatching {
                val result = metaRepository.getMetaFromPrimaryAddon(entry.type, entry.id)
                    .firstOrNull { it is NetworkResult.Success }
                val logo = (result as? NetworkResult.Success)?.data?.logo
                if (logo != null) {
                    libraryPreferences.updateLogo(entry.id, entry.type, logo)
                }
            }.onFailure { Log.w("LibraryRepo", "Logo hydration failed for ${entry.id}", it) }
        }
    }
}

private val LibraryEntryInput.isServerItem: Boolean
    get() = ServerItemRef.isServerId(itemId)
