package com.nuvio.tv.data.repository

import android.content.Context
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.LibraryMembershipLookup
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.trakt.traktBestBackdropUrl
import com.nuvio.tv.core.trakt.traktBestLogoUrl
import com.nuvio.tv.core.trakt.traktBestPosterUrl
import com.nuvio.tv.data.local.CachedTraktLibraryEntry
import com.nuvio.tv.data.local.CachedTraktListTab
import com.nuvio.tv.data.local.TraktLibraryDiskSnapshot
import com.nuvio.tv.data.local.TraktLibraryMarkers
import com.nuvio.tv.data.local.TraktLibraryStorage
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktCreateOrUpdateListRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemsMutationRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemsMutationResponseDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListMovieRequestItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListShowRequestItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListSummaryDto
import com.nuvio.tv.data.remote.dto.trakt.TraktReorderListsRequestDto
import com.nuvio.tv.data.trakt.TraktSyncRepository
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import com.nuvio.tv.domain.model.LibraryListPrivacy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import retrofit2.Response

@Singleton
class TraktLibraryService @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val traktApi: TraktApi,
    private val traktAuthService: TraktAuthService,
    private val profileManager: ProfileManager,
    private val storage: TraktLibraryStorage,
    private val syncRepository: TraktSyncRepository
) {
    private data class Snapshot(
        val listTabs: List<LibraryListTab> = emptyList(),
        val entriesByList: Map<String, List<LibraryEntry>> = emptyMap(),
        val allEntries: List<LibraryEntry> = emptyList(),
        val membershipByContent: Map<String, Set<String>> = emptyMap(),
        val updatedAtMs: Long = 0L,
        val markers: TraktLibraryMarkers = TraktLibraryMarkers()
    )

    private enum class RefreshMode { AUTOMATIC, CHANGED, FULL }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshotState = MutableStateFlow(Snapshot())
    private val refreshingState = MutableStateFlow(false)
    private val refreshMutex = Mutex()
    private val loadMutex = Mutex()
    private val storageMutex = Mutex()
    private val mutationLock = Any()
    private val activeMutations = MutableStateFlow(0)
    private var mutationVersion = 0L
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    @Volatile
    private var lastRefreshMs: Long = 0L
    @Volatile
    private var loadedProfileId: Int? = null
    @Volatile
    private var profileGeneration = 0L
    @Volatile
    private var storedContent: Triple<List<LibraryListTab>, Map<String, List<LibraryEntry>>, TraktLibraryMarkers>? = null

    private val cacheTtlMs = 60_000L
    private val fullRefreshIntervalMs = 24L * 60L * 60L * 1_000L
    private val listFetchConcurrency = 3

    init {
        scope.launch {
            profileManager.activeProfileId
                .collectLatest { profileId ->
                    if (loadedProfileId != profileId) {
                        profileGeneration += 1L
                        loadedProfileId = null
                        storedContent = null
                        snapshotState.value = Snapshot()
                        lastRefreshMs = 0L
                    }
                    loadProfile(profileId)
                    refresh(RefreshMode.AUTOMATIC)
                }
        }
        scope.launch {
            var lastMarker: Pair<Int, String>? = null
            syncRepository.state
                .map { state ->
                    state.snapshot.activities?.let { "${it.watchlistUpdatedAt}|${it.listsUpdatedAt}" }
                }
                .distinctUntilChanged()
                .collect { marker ->
                    if (marker == null) return@collect
                    val profileId = profileManager.activeProfileId.value
                    val previous = lastMarker
                    lastMarker = profileId to marker
                    if (previous != null && previous.first == profileId && previous.second != marker) {
                        refresh(RefreshMode.CHANGED)
                    }
                }
        }
    }

    fun observeListTabs(): Flow<List<LibraryListTab>> {
        return snapshotState
            .map { it.listTabs }
            .distinctUntilChanged()
            .onStart { ensureFreshAsync() }
    }

    fun observeAllItems(): Flow<List<LibraryEntry>> {
        return snapshotState
            .map { it.allEntries }
            .distinctUntilChanged()
            .onStart { ensureFreshAsync() }
    }

    fun observeMembershipLookup(): Flow<LibraryMembershipLookup> {
        return snapshotState
            .map { snapshot ->
                LibraryMembershipLookup { itemId, itemType ->
                    snapshot.membershipByContent[contentKey(itemId = itemId, itemType = itemType)].orEmpty().isNotEmpty()
                }
            }
            .onStart { ensureFreshAsync() }
    }

    fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> {
        val key = contentKey(itemId = itemId, itemType = itemType)
        return snapshotState
            .map { snapshot -> snapshot.membershipByContent[key].orEmpty() }
            .distinctUntilChanged()
            .onStart { ensureFreshAsync() }
    }

    fun observeIsRefreshing(): Flow<Boolean> {
        return refreshingState
    }

    suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        ensureAvailable()
        val snapshot = snapshotState.value
        val key = contentKey(item.itemId, item.itemType)
        val memberships = snapshot.membershipByContent[key].orEmpty()
        val map = snapshot.listTabs.associate { tab ->
            tab.key to memberships.contains(tab.key)
        }
        return ListMembershipSnapshot(listMembership = map)
    }

    suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges
    ) {
        val current = getMembershipSnapshot(item).listMembership
        val desired = changes.desiredMembership

        desired.forEach { (listKey, after) ->
            val before = current[listKey] == true
            if (before == after) return@forEach

            if (listKey == WATCHLIST_KEY) {
                if (after) {
                    performOptimisticMutation(
                        optimistic = { snapshot -> addItemToList(snapshot, item, WATCHLIST_KEY) }
                    ) {
                        addToWatchlist(item)
                    }
                } else {
                    performOptimisticMutation(
                        optimistic = { snapshot -> removeItemFromList(snapshot, item, WATCHLIST_KEY) }
                    ) {
                        removeFromWatchlist(item)
                    }
                }
            } else {
                val listId = listIdFromKey(listKey) ?: return@forEach
                if (after) {
                    performOptimisticMutation(
                        optimistic = { snapshot -> addItemToList(snapshot, item, listKey) }
                    ) {
                        addToPersonalList(listId, item)
                    }
                } else {
                    performOptimisticMutation(
                        optimistic = { snapshot -> removeItemFromList(snapshot, item, listKey) }
                    ) {
                        removeFromPersonalList(listId, item)
                    }
                }
            }
        }
    }

    suspend fun createPersonalList(
        name: String,
        description: String?,
        privacy: LibraryListPrivacy
    ) {
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.createUserList(
                authorization = authHeader,
                id = ME_PATH,
                body = TraktCreateOrUpdateListRequestDto(
                    name = name,
                    description = description,
                    privacy = privacy.apiValue
                )
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

        if (!response.isSuccessful) {
            throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_create_list_failed)))
        }

        val createdTab = response.body()?.let(::mapListTab)
        if (createdTab == null) {
            refresh(RefreshMode.FULL)
            return
        }
        val (current, updated) = synchronized(mutationLock) {
            if (!isCurrent(profileId, generation)) return
            val current = snapshotState.value
            val existingTabKeys = current.listTabs.map { it.key }.toSet()
            val nonDuplicateTabs = current.listTabs.filterNot { it.key == createdTab.key }
            val updatedTabs = nonDuplicateTabs + createdTab
            val updatedEntries = if (createdTab.key in existingTabKeys) {
                current.entriesByList
            } else {
                current.entriesByList + (createdTab.key to emptyList())
            }
            mutationVersion += 1L
            val updated = rebuildSnapshot(updatedTabs, updatedEntries).copy(markers = current.markers)
            snapshotState.value = updated
            current to updated
        }
        if (current.updatedAtMs > 0L) save(profileId, generation, updated)
    }

    suspend fun updatePersonalList(
        listId: String,
        name: String,
        description: String?,
        privacy: LibraryListPrivacy
    ) {
        performOptimisticMutation(
            optimistic = { snapshot ->
                val updatedTabs = snapshot.listTabs.map { tab ->
                    if (matchesPersonalListIdentifier(tab, listId)) {
                        tab.copy(title = name, description = description, privacy = privacy)
                    } else {
                        tab
                    }
                }
                rebuildSnapshot(updatedTabs, snapshot.entriesByList)
            }
        ) {
            val response = traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.updateUserList(
                    authorization = authHeader,
                    id = ME_PATH,
                    listId = listId,
                    body = TraktCreateOrUpdateListRequestDto(
                        name = name,
                        description = description,
                        privacy = privacy.apiValue
                    )
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

            if (!response.isSuccessful) {
                throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_update_list_failed)))
            }
        }
    }

    suspend fun deletePersonalList(listId: String) {
        performOptimisticMutation(
            optimistic = { snapshot ->
                val removedKeys = snapshot.listTabs
                    .filter { matchesPersonalListIdentifier(it, listId) }
                    .map { it.key }
                    .toSet()
                val updatedTabs = snapshot.listTabs.filterNot { it.key in removedKeys }
                val updatedEntries = snapshot.entriesByList.filterKeys { it !in removedKeys }
                rebuildSnapshot(updatedTabs, updatedEntries)
            }
        ) {
            val response = traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.deleteUserList(
                    authorization = authHeader,
                    id = ME_PATH,
                    listId = listId
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

            if (!response.isSuccessful && response.code() != 204) {
                throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_delete_list_failed)))
            }
        }
    }

    suspend fun reorderPersonalLists(orderedListIds: List<String>) {
        val rank = orderedListIds.mapNotNull { raw ->
            raw.removePrefix(PERSONAL_KEY_PREFIX).toLongOrNull()
        }
        if (rank.isEmpty()) return

        performOptimisticMutation(
            optimistic = { snapshot ->
                val personalTabs = snapshot.listTabs.filter { it.type == LibraryListTab.Type.PERSONAL }
                val orderedTabs = orderedListIds.mapNotNull { id ->
                    personalTabs.firstOrNull { matchesPersonalListIdentifier(it, id) }
                }.distinctBy { it.key }
                val remainingTabs = snapshot.listTabs.filter { tab ->
                    tab.type != LibraryListTab.Type.PERSONAL || orderedTabs.none { it.key == tab.key }
                }
                rebuildSnapshot(
                    tabs = remainingTabs + orderedTabs,
                    rawEntriesByList = snapshot.entriesByList
                )
            }
        ) {
            val response = traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.reorderUserLists(
                    authorization = authHeader,
                    id = ME_PATH,
                    body = TraktReorderListsRequestDto(rank = rank)
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

            if (!response.isSuccessful) {
                throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_reorder_lists_failed)))
            }
        }
    }

    suspend fun refreshNow() {
        refresh(RefreshMode.FULL)
    }


    suspend fun clearCurrentProfile() = withContext(Dispatchers.IO) {
        val profileId = profileManager.activeProfileId.value
        storageMutex.withLock {
            profileGeneration += 1L
            storedContent = null
            storage.remove(profileId)
        }
        if (profileId == profileManager.activeProfileId.value) {
            loadedProfileId = profileId
            snapshotState.value = Snapshot()
            lastRefreshMs = 0L
        }
    }

    private suspend fun ensureLoaded() {
        val profileId = profileManager.activeProfileId.value
        if (loadedProfileId != profileId) loadProfile(profileId)
    }

    private suspend fun loadProfile(profileId: Int) = loadMutex.withLock {
        if (loadedProfileId == profileId) return@withLock
        val generation = profileGeneration
        val restored = try {
            storage.load(profileId)
                ?.takeIf(String::isNotBlank)
                ?.let(::decodeSnapshot)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Unable to restore the Trakt library snapshot", error)
            null
        }
        if (isCurrent(profileId, generation)) {
            loadedProfileId = profileId
            if (restored != null && snapshotState.value.updatedAtMs == 0L) {
                snapshotState.value = restored
                storedContent = Triple(restored.listTabs, restored.entriesByList, restored.markers)
            }
        }
    }

    private fun isCurrent(profileId: Int, generation: Long): Boolean =
        profileId == profileManager.activeProfileId.value && generation == profileGeneration

    private suspend fun save(profileId: Int, generation: Long, snapshot: Snapshot) = withContext(Dispatchers.IO) {
        val content = Triple(snapshot.listTabs, snapshot.entriesByList, snapshot.markers)
        if (!isCurrent(profileId, generation) || storedContent == content) return@withContext
        val payload = encodeSnapshot(snapshot)
        storageMutex.withLock {
            if (!isCurrent(profileId, generation)) return@withLock
            try {
                storage.save(profileId, payload)
                storedContent = content
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Unable to store the Trakt library snapshot", error)
            }
        }
    }

    private fun encodeSnapshot(snapshot: Snapshot): String =
        json.encodeToString(
            TraktLibraryDiskSnapshot.serializer(),
            TraktLibraryDiskSnapshot(
                version = STORAGE_VERSION,
                updatedAtMs = snapshot.updatedAtMs,
                listTabs = snapshot.listTabs.map(CachedTraktListTab::fromDomain),
                entriesByList = snapshot.entriesByList.mapValues { (_, entries) ->
                    entries.map(CachedTraktLibraryEntry::fromDomain)
                },
                markers = snapshot.markers
            )
        )

    private fun decodeSnapshot(payload: String): Snapshot? {
        val stored = json.decodeFromString(TraktLibraryDiskSnapshot.serializer(), payload)
        if (stored.version != STORAGE_VERSION) return null
        val watchlistTitle = appContext.getString(R.string.library_watchlist)
        return rebuildSnapshot(
            tabs = stored.listTabs.map { it.toDomain(watchlistTitleOverride = watchlistTitle) },
            rawEntriesByList = stored.entriesByList.mapValues { (_, entries) ->
                entries.map(CachedTraktLibraryEntry::toDomain)
            },
            updatedAtMs = stored.updatedAtMs
        ).copy(markers = stored.markers)
    }

    private fun ensureFreshAsync() {
        if (refreshingState.value || isRecentlyRefreshed()) return
        scope.launch { ensureFresh() }
    }

    suspend fun ensureFresh() {
        refresh(RefreshMode.AUTOMATIC)
    }

    private suspend fun ensureAvailable() {
        ensureLoaded()
        if (snapshotState.value.updatedAtMs > 0L) ensureFreshAsync() else ensureFresh()
    }

    private fun isRecentlyRefreshed(): Boolean =
        System.currentTimeMillis() - lastRefreshMs <= cacheTtlMs && snapshotState.value.updatedAtMs > 0L

    private suspend fun refresh(mode: RefreshMode): Boolean {
        ensureLoaded()
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        if (mode == RefreshMode.AUTOMATIC && isRecentlyRefreshed()) return true
        syncRepository.ensureLoaded()
        if (mode == RefreshMode.AUTOMATIC && snapshotState.value.updatedAtMs > 0L) {
            syncRepository.refresh(TrackingRefreshIntent.AUTOMATIC)
        }
        return refreshMutex.withLock {
            if (!isCurrent(profileId, generation)) return@withLock false
            if (mode == RefreshMode.AUTOMATIC && isRecentlyRefreshed()) return@withLock true
            val now = System.currentTimeMillis()
            val full = mode == RefreshMode.FULL || snapshotState.value.let { current ->
                current.updatedAtMs == 0L || now - current.markers.fullRefreshAtMs >= fullRefreshIntervalMs
            }
            if (!full && !hasRemoteChanges(snapshotState.value)) {
                lastRefreshMs = now
                return@withLock true
            }

            refreshingState.value = true
            try {
                val refreshed = runCatching { fetchAndPublish(profileId, generation, full) }.getOrNull()
                if (!isCurrent(profileId, generation)) return@withLock false
                lastRefreshMs = now
                if (refreshed != null) save(profileId, generation, refreshed)
                refreshed != null
            } finally {
                refreshingState.value = false
            }
        }
    }

    private fun hasRemoteChanges(snapshot: Snapshot): Boolean {
        val activities = syncRepository.state.value.snapshot.activities
        return isChanged(snapshot.markers.watchlistUpdatedAt, activities?.watchlistUpdatedAt) ||
            isChanged(snapshot.markers.listsUpdatedAt, activities?.listsUpdatedAt)
    }

    private fun isChanged(stored: String?, current: String?): Boolean =
        stored == null || (current != null && stored != current)

    private suspend fun fetchAndPublish(profileId: Int, generation: Long, full: Boolean): Snapshot? {
        while (true) {
            activeMutations.first { it == 0 }
            val (version, previous) = synchronized(mutationLock) { mutationVersion to snapshotState.value }
            val fetched = fetchSnapshot(previous, full)
            synchronized(mutationLock) {
                if (!isCurrent(profileId, generation)) return null
                if (version == mutationVersion && activeMutations.value == 0) {
                    snapshotState.value = fetched
                    return fetched
                }
            }
        }
    }

    private suspend fun performOptimisticMutation(
        optimistic: (Snapshot) -> Snapshot,
        mutation: suspend () -> Unit
    ) {
        val profileId = profileManager.activeProfileId.value
        val generation = profileGeneration
        val before = synchronized(mutationLock) {
            val before = snapshotState.value
            snapshotState.value = optimistic(before).copy(markers = before.markers)
            mutationVersion += 1L
            activeMutations.value += 1
            before
        }
        try {
            mutation()
        } catch (error: Throwable) {
            if (isCurrent(profileId, generation)) snapshotState.value = before
            throw error
        } finally {
            synchronized(mutationLock) { activeMutations.value -= 1 }
        }
        if (before.updatedAtMs > 0L) save(profileId, generation, snapshotState.value)
    }

    private fun addItemToList(snapshot: Snapshot, item: LibraryEntryInput, listKey: String): Snapshot {
        val key = contentKey(item.itemId, item.itemType)
        val normalizedType = normalizeItemType(item.itemType)
        val normalizedId = normalizeContentId(resolveIds(item), fallback = item.itemId.trim())
            .ifBlank { item.itemId.trim() }
        val existing = snapshot.allEntries.firstOrNull { contentKey(it.id, it.type) == key }
        val entry = (existing ?: LibraryEntry(
            id = normalizedId,
            type = normalizedType,
            name = item.title.ifBlank { normalizedId },
            poster = item.poster,
            posterShape = item.posterShape,
            background = item.background,
            logo = item.logo,
            description = item.description,
            releaseInfo = item.releaseInfo ?: item.year?.toString(),
            imdbRating = item.imdbRating,
            genres = item.genres,
            addonBaseUrl = item.addonBaseUrl,
            imdbId = item.imdbId,
            tmdbId = item.tmdbId,
            traktId = item.traktId,
            rawPosterUrl = item.poster
        )).copy(
            listedAt = System.currentTimeMillis(),
            listKeys = existing?.listKeys.orEmpty() + listKey
        )

        val existingEntries = snapshot.entriesByList[listKey].orEmpty()
        val updatedListEntries = listOf(entry) + existingEntries.filterNot { contentKey(it.id, it.type) == key }
        val updatedEntriesByList = snapshot.entriesByList + (listKey to updatedListEntries)
        return rebuildSnapshot(snapshot.listTabs, updatedEntriesByList)
    }

    private fun removeItemFromList(snapshot: Snapshot, item: LibraryEntryInput, listKey: String): Snapshot {
        val key = contentKey(item.itemId, item.itemType)
        val updatedEntriesByList = snapshot.entriesByList + (
            listKey to snapshot.entriesByList[listKey].orEmpty()
                .filterNot { contentKey(it.id, it.type) == key }
        )
        return rebuildSnapshot(snapshot.listTabs, updatedEntriesByList)
    }

    private fun rebuildSnapshot(
        tabs: List<LibraryListTab>,
        rawEntriesByList: Map<String, List<LibraryEntry>>,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Snapshot {
        // Key each entry once: contentKey parses ids and this runs over the whole library.
        val keyedEntriesByList = rawEntriesByList.mapValues { (_, entries) ->
            entries.map { entry -> contentKey(entry.id, entry.type) to entry }
        }

        val membership = mutableMapOf<String, MutableSet<String>>()
        keyedEntriesByList.forEach { (listKey, entries) ->
            entries.forEach { (key, entry) ->
                for (alias in allContentKeys(entry, key)) {
                    membership.getOrPut(alias) { mutableSetOf() }.add(listKey)
                }
            }
        }

        val linkedEntriesByList = keyedEntriesByList.mapValues { (_, entries) ->
            entries.map { (key, entry) -> key to entry.copy(listKeys = membership[key].orEmpty()) }
        }

        val allEntriesByContent = linkedMapOf<String, LibraryEntry>()
        linkedEntriesByList.values.flatten()
            .sortedByDescending { (_, entry) -> entry.listedAt }
            .forEach { (key, entry) -> allEntriesByContent[key] = entry }

        return Snapshot(
            listTabs = tabs,
            entriesByList = linkedEntriesByList.mapValues { (_, entries) -> entries.map { it.second } },
            allEntries = allEntriesByContent.values.sortedByDescending { it.listedAt },
            membershipByContent = membership.mapValues { it.value.toSet() },
            updatedAtMs = updatedAtMs
        )
    }

    private suspend fun fetchSnapshot(previous: Snapshot, full: Boolean): Snapshot {
        val activities = syncRepository.state.value.snapshot.activities
        val markers = previous.markers
        val watchlistEntries = if (full || isChanged(markers.watchlistUpdatedAt, activities?.watchlistUpdatedAt)) {
            fetchWatchlistEntries()
        } else {
            previous.entriesByList[WATCHLIST_KEY].orEmpty()
        }

        val personalLists = if (full || isChanged(markers.listsUpdatedAt, activities?.listsUpdatedAt)) {
            fetchPersonalLists(previous.takeUnless { full })
        } else {
            PersonalListFetchResult(
                tabs = previous.listTabs.filter { it.type == LibraryListTab.Type.PERSONAL },
                entriesByList = previous.entriesByList - WATCHLIST_KEY,
                listUpdatedAt = markers.listUpdatedAt
            )
        }
        val personalTabs = personalLists.tabs
        val personalEntriesByList = personalLists.entriesByList

        val tabs = buildList {
            add(
                LibraryListTab(
                    key = WATCHLIST_KEY,
                    title = appContext.getString(R.string.library_watchlist),
                    type = LibraryListTab.Type.WATCHLIST,
                    sortBy = "rank",
                    sortHow = "asc"
                )
            )
            addAll(personalTabs)
        }

        val rawEntriesByList = linkedMapOf<String, List<LibraryEntry>>().apply {
            put(WATCHLIST_KEY, watchlistEntries)
            personalTabs.forEach { tab ->
                put(tab.key, personalEntriesByList[tab.key].orEmpty())
            }
        }

        return rebuildSnapshot(tabs, rawEntriesByList).copy(
            markers = TraktLibraryMarkers(
                watchlistUpdatedAt = activities?.watchlistUpdatedAt ?: markers.watchlistUpdatedAt,
                listsUpdatedAt = activities?.listsUpdatedAt ?: markers.listsUpdatedAt,
                listUpdatedAt = personalLists.listUpdatedAt,
                fullRefreshAtMs = if (full) System.currentTimeMillis() else markers.fullRefreshAtMs
            )
        )
    }

    private suspend fun fetchWatchlistEntries(): List<LibraryEntry> {
        val movies = fetchAllPages<TraktListItemDto> { page ->
            traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.getUserWatchlist(
                    authorization = authHeader,
                    id = ME_PATH,
                    type = "movies",
                    sort = "rank",
                    page = page
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_fetch_watchlist_movies))
        }

        val shows = fetchAllPages<TraktListItemDto> { page ->
            traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.getUserWatchlist(
                    authorization = authHeader,
                    id = ME_PATH,
                    type = "shows",
                    sort = "rank",
                    page = page
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_fetch_watchlist_shows))
        }

        return (movies + shows)
            .mapNotNull { mapListItem(listKey = WATCHLIST_KEY, item = it) }
            .sortedWith(
                compareBy<LibraryEntry> { it.traktRank ?: Int.MAX_VALUE }
                    .thenByDescending { it.listedAt }
            )
    }

    private data class PersonalListFetchResult(
        val tabs: List<LibraryListTab>,
        val entriesByList: Map<String, List<LibraryEntry>>,
        val listUpdatedAt: Map<String, String>
    )

    private suspend fun fetchPersonalLists(previous: Snapshot?): PersonalListFetchResult {
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.getUserLists(
                authorization = authHeader,
                id = ME_PATH
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_fetch_personal_lists))

        if (!response.isSuccessful) {
            throw IllegalStateException("${appContext.getString(com.nuvio.tv.R.string.trakt_library_error_fetch_personal_lists)} (${response.code()})")
        }

        val personal = response.body().orEmpty()
            .filter { it.type.equals("personal", ignoreCase = true) }

        val updatedAtByKey = mutableMapOf<String, String>()
        val tabs = personal.mapNotNull { list ->
            mapListTab(list)?.also { tab -> list.updatedAt?.let { updatedAtByKey[tab.key] = it } }
        }
        val entriesByList = coroutineScope {
            val semaphore = Semaphore(listFetchConcurrency)
            tabs.map { tab ->
                async {
                    val unchanged = previous?.unchangedEntries(tab, updatedAtByKey[tab.key])
                    if (unchanged != null) return@async tab.key to unchanged
                    semaphore.withPermit {
                        val listIdPath = tab.traktListId?.toString() ?: tab.slug
                        if (listIdPath.isNullOrBlank()) {
                            tab.key to emptyList()
                        } else {
                            val movies = fetchPersonalListItems(
                                listIdPath = listIdPath,
                                type = "movie",
                                listKey = tab.key,
                                sortBy = tab.sortBy,
                                sortHow = tab.sortHow
                            )
                            val shows = fetchPersonalListItems(
                                listIdPath = listIdPath,
                                type = "show",
                                listKey = tab.key,
                                sortBy = tab.sortBy,
                                sortHow = tab.sortHow
                            )
                            tab.key to (movies + shows).sortedWith(
                                compareBy<LibraryEntry> { it.traktRank ?: Int.MAX_VALUE }
                                    .thenByDescending { it.listedAt }
                            )
                        }
                    }
                }
            }.map { it.await() }.toMap()
        }

        return PersonalListFetchResult(
            tabs = tabs,
            entriesByList = entriesByList,
            listUpdatedAt = updatedAtByKey
        )
    }

    private fun Snapshot.unchangedEntries(tab: LibraryListTab, updatedAt: String?): List<LibraryEntry>? {
        if (updatedAt == null || markers.listUpdatedAt[tab.key] != updatedAt) return null
        val stored = listTabs.firstOrNull { it.key == tab.key } ?: return null
        if (stored.sortBy != tab.sortBy || stored.sortHow != tab.sortHow) return null
        return entriesByList[tab.key]
    }

    private suspend fun fetchPersonalListItems(
        listIdPath: String,
        type: String,
        listKey: String,
        sortBy: String?,
        sortHow: String?
    ): List<LibraryEntry> {
        val items = fetchAllPages<TraktListItemDto> { page ->
            traktAuthService.executeAuthorizedRequest { authHeader ->
                traktApi.getUserListItems(
                    authorization = authHeader,
                    id = ME_PATH,
                    listId = listIdPath,
                    type = type,
                    page = page,
                    sortBy = sortBy?.takeIf { it.isNotBlank() },
                    sortHow = sortHow?.takeIf { it.isNotBlank() }
                )
            } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_fetch_list_items))
        }
        return items.mapNotNull { mapListItem(listKey = listKey, item = it) }
    }

    private fun mapListTab(dto: TraktListSummaryDto): LibraryListTab? {
        val traktId = dto.ids?.trakt
        val slug = dto.ids?.slug
        val listIdPath = traktId?.toString() ?: slug ?: return null

        return LibraryListTab(
            key = PERSONAL_KEY_PREFIX + listIdPath,
            title = dto.name?.takeIf { it.isNotBlank() } ?: appContext.getString(com.nuvio.tv.R.string.library_list_fallback_title),
            type = LibraryListTab.Type.PERSONAL,
            traktListId = traktId,
            slug = slug,
            description = dto.description,
            privacy = LibraryListPrivacy.fromApi(dto.privacy),
            sortBy = dto.sortBy,
            sortHow = dto.sortHow
        )
    }

    private fun mapListItem(listKey: String, item: TraktListItemDto): LibraryEntry? {
        val movie = item.movie
        val show = item.show
        val normalizedType = when (item.type?.lowercase()) {
            "movie" -> "movie"
            "show" -> "series"
            else -> return null
        }

        val mediaTitle = when (normalizedType) {
            "movie" -> movie?.title
            else -> show?.title
        }

        val mediaYear = when (normalizedType) {
            "movie" -> movie?.year
            else -> show?.year
        }

        val ids = when (normalizedType) {
            "movie" -> movie?.ids
            else -> show?.ids
        }

        val images = when (normalizedType) {
            "movie" -> movie?.images
            else -> show?.images
        }

        val overview = when (normalizedType) {
            "movie" -> movie?.overview
            else -> show?.overview
        }

        val releaseDate = when (normalizedType) {
            "movie" -> movie?.released
            else -> show?.firstAired
        }

        val rating = when (normalizedType) {
            "movie" -> movie?.rating
            else -> show?.rating
        }

        val genres = when (normalizedType) {
            "movie" -> movie?.genres
            else -> show?.genres
        }

        val fallbackId = when {
            ids?.trakt != null -> "trakt:${ids.trakt}"
            item.id != null -> "trakt-item:${item.id}"
            !mediaTitle.isNullOrBlank() -> "${normalizedType}:${mediaTitle.lowercase()}:${mediaYear ?: 0}"
            else -> null
        } ?: return null

        val contentId = normalizeContentId(ids, fallback = fallbackId)
        if (contentId.isBlank()) return null

        return LibraryEntry(
            id = contentId,
            type = normalizedType,
            name = mediaTitle ?: contentId,
            // Do NOT use Trakt-provided images for poster/background/logo.
            // Let the configured metadata addon resolve artwork instead (#2753).
            // Trakt's embedded images (Fanart.tv/TMDB) bypass the user's preferred
            // addon (AIOMetadata → TVDB/BetterPosters), overwriting custom artwork.
            poster = null,
            background = null,
            logo = null,
            description = overview?.takeIf { it.isNotBlank() },
            releaseInfo = mediaYear?.toString() ?: releaseDate?.take(4),
            imdbRating = rating?.toFloat(),
            genres = genres.orEmpty(),
            addonBaseUrl = null,
            listKeys = setOf(listKey),
            listedAt = parseIsoToMillis(item.listedAt),
            traktRank = item.rank,
            imdbId = ids?.imdb?.takeIf { it.isNotBlank() },
            tmdbId = ids?.tmdb,
            traktId = ids?.trakt,
            rawPosterUrl = images.traktBestPosterUrl()
        )
    }

    private suspend fun addToWatchlist(item: LibraryEntryInput) {
        val body = buildMutationBody(item)
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.addToWatchlist(
                authorization = authHeader,
                body = body
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

        if (!response.isSuccessful || !isSuccessfulAddResponse(response.body())) {
            throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_add_watchlist_failed)))
        }
    }

    private suspend fun removeFromWatchlist(item: LibraryEntryInput) {
        val body = buildMutationBody(item)
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.removeFromWatchlist(
                authorization = authHeader,
                body = body
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

        if (!response.isSuccessful) {
            throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_remove_watchlist_failed)))
        }
    }

    private suspend fun addToPersonalList(listId: String, item: LibraryEntryInput) {
        val body = buildMutationBody(item)
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.addUserListItems(
                authorization = authHeader,
                id = ME_PATH,
                listId = listId,
                body = body
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

        if (!response.isSuccessful || !isSuccessfulAddResponse(response.body())) {
            throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_add_to_list_failed)))
        }
    }

    private suspend fun removeFromPersonalList(listId: String, item: LibraryEntryInput) {
        val body = buildMutationBody(item)
        val response = traktAuthService.executeAuthorizedRequest { authHeader ->
            traktApi.removeUserListItems(
                authorization = authHeader,
                id = ME_PATH,
                listId = listId,
                body = body
            )
        } ?: throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_request_failed))

        if (!response.isSuccessful) {
            throw IllegalStateException(errorMessageForCode(response.code(), appContext.getString(com.nuvio.tv.R.string.trakt_library_error_remove_from_list_failed)))
        }
    }

    private fun buildMutationBody(item: LibraryEntryInput): TraktListItemsMutationRequestDto {
        val ids = resolveIds(item)
        if (!ids.hasAnyId()) {
            throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_missing_compatible_ids))
        }

        val normalizedType = normalizeItemType(item.itemType)
        return if (normalizedType == "movie") {
            TraktListItemsMutationRequestDto(
                movies = listOf(
                    TraktListMovieRequestItemDto(
                        title = item.title,
                        year = item.year,
                        ids = ids
                    )
                )
            )
        } else {
            TraktListItemsMutationRequestDto(
                shows = listOf(
                    TraktListShowRequestItemDto(
                        title = item.title,
                        year = item.year,
                        ids = ids
                    )
                )
            )
        }
    }

    private fun resolveIds(item: LibraryEntryInput): TraktIdsDto {
        val parsed = parseContentIds(item.itemId)
        return TraktIdsDto(
            trakt = item.traktId ?: parsed.trakt,
            imdb = item.imdbId ?: parsed.imdb,
            tmdb = item.tmdbId ?: parsed.tmdb
        )
    }

    private fun isSuccessfulAddResponse(body: TraktListItemsMutationResponseDto?): Boolean {
        val added = body?.added
        val existing = body?.existing
        val addCount = (added?.movies ?: 0) + (added?.shows ?: 0) + (added?.seasons ?: 0) + (added?.episodes ?: 0)
        val existingCount = (existing?.movies ?: 0) + (existing?.shows ?: 0) + (existing?.seasons ?: 0) + (existing?.episodes ?: 0)
        return addCount > 0 || existingCount > 0
    }

    private fun errorMessageForCode(code: Int, defaultMessage: String): String {
        return when (code) {
            401, 403 -> appContext.getString(com.nuvio.tv.R.string.trakt_library_error_auth_expired)
            404 -> appContext.getString(com.nuvio.tv.R.string.trakt_library_error_list_not_found)
            420 -> appContext.getString(com.nuvio.tv.R.string.trakt_library_error_list_limit_reached)
            else -> "$defaultMessage ($code)"
        }
    }

    private fun listIdFromKey(key: String): String? {
        if (!key.startsWith(PERSONAL_KEY_PREFIX)) return null
        return key.removePrefix(PERSONAL_KEY_PREFIX).takeIf { it.isNotBlank() }
    }

    private fun matchesPersonalListIdentifier(tab: LibraryListTab, identifier: String): Boolean {
        if (tab.type != LibraryListTab.Type.PERSONAL) return false
        val normalized = identifier.removePrefix(PERSONAL_KEY_PREFIX)
        val tabKeySuffix = tab.key.removePrefix(PERSONAL_KEY_PREFIX)
        return tab.key == "$PERSONAL_KEY_PREFIX$normalized" ||
            tabKeySuffix == normalized ||
            tab.traktListId?.toString() == normalized ||
            tab.slug == normalized
    }

    private fun contentKey(itemId: String, itemType: String): String {
        val normalizedType = normalizeItemType(itemType)
        val parsed = parseContentIds(itemId)
        val normalizedId = normalizeContentId(toTraktIds(parsed), fallback = itemId.trim())
        val stableId = normalizedId.ifBlank { itemId.trim() }
        return "$normalizedType:$stableId"
    }

    private fun allContentKeys(entry: LibraryEntry, primaryKey: String): Set<String> {
        val type = normalizeItemType(entry.type)
        val keys = mutableSetOf(primaryKey)
        entry.imdbId?.takeIf { it.isNotBlank() }?.let { keys.add("$type:$it") }
        entry.tmdbId?.let { keys.add("$type:tmdb:$it") }
        entry.traktId?.let { keys.add("$type:trakt:$it") }
        return keys
    }

    private fun normalizeItemType(itemType: String): String {
        return when (itemType.lowercase()) {
            "movie" -> "movie"
            "series", "show", "tv" -> "series"
            else -> itemType.lowercase()
        }
    }

    private suspend fun <T> fetchAllPages(
        fetch: suspend (page: Int) -> Response<List<T>>
    ): List<T> {
        val allItems = mutableListOf<T>()
        var currentPage = 1
        while (true) {
            val response = fetch(currentPage)
            if (!response.isSuccessful) {
                throw IllegalStateException(appContext.getString(com.nuvio.tv.R.string.trakt_library_error_paginated_fetch_failed, response.code()))
            }
            allItems.addAll(response.body().orEmpty())
            val pageCount = response.headers()["X-Pagination-Page-Count"]?.toIntOrNull() ?: 1
            if (currentPage >= pageCount) break
            currentPage++
        }
        return allItems
    }

    companion object {
        const val WATCHLIST_KEY = "watchlist"
        const val PERSONAL_KEY_PREFIX = "personal:"
        private const val ME_PATH = "me"
        private const val STORAGE_VERSION = 1
        private const val TAG = "TraktLibraryService"
    }
}
