package com.nuvio.tv.data.repository

import android.content.Context
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.trakt.traktBestBackdropUrl
import com.nuvio.tv.core.trakt.traktBestLogoUrl
import com.nuvio.tv.core.trakt.traktBestPosterUrl
import com.nuvio.tv.data.local.CachedTraktLibraryEntry
import com.nuvio.tv.data.local.CachedTraktListTab
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.local.TraktLibraryDiskSnapshot
import com.nuvio.tv.data.local.TraktLibraryStore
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
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import com.nuvio.tv.domain.model.LibraryListPrivacy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton
import retrofit2.Response

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class TraktLibraryService @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val traktApi: TraktApi,
    private val traktAuthService: TraktAuthService,
    private val profileManager: ProfileManager,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val libraryStore: TraktLibraryStore
) {
    private data class LibraryAuthScope(
        val profileId: Int,
        val authenticated: Boolean,
        val accountKey: String?
    )

    private data class Snapshot(
        val listTabs: List<LibraryListTab> = emptyList(),
        val entriesByList: Map<String, List<LibraryEntry>> = emptyMap(),
        val allEntries: List<LibraryEntry> = emptyList(),
        val membershipByContent: Map<String, Set<String>> = emptyMap(),
        val updatedAtMs: Long = 0L
    )

    private data class PersistedContentKey(
        val profileId: Int,
        val accountKey: String?,
        val listTabs: List<LibraryListTab>,
        val entriesByList: Map<String, List<LibraryEntry>>
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshotState = MutableStateFlow(Snapshot())
    private val refreshingState = MutableStateFlow(false)
    private val refreshMutex = Mutex()
    private val initialScopeLoaded = CompletableDeferred<Unit>()
    @Volatile
    private var lastRefreshAttemptMs: Long = 0L
    private var hasInitializedScope = false
    @Volatile
    private var activeProfileId: Int = profileManager.activeProfileId.value
    @Volatile
    private var activeAuthenticated: Boolean = false
    @Volatile
    private var activeAccountKey: String? = null
    @Volatile
    private var loadedSnapshotAccountKey: String? = null
    @Volatile
    private var lastPersistedContent: PersistedContentKey? = null
    private var profileRefreshJob: Job? = null

    private val cacheTtlMs = 60_000L
    private val listFetchConcurrency = 3

    init {
        scope.launch {
            profileManager.activeProfileId
                .flatMapLatest { profileId ->
                    traktAuthDataStore.stateForProfile(profileId)
                        .map { auth ->
                            LibraryAuthScope(
                                profileId = profileId,
                                authenticated = auth.isAuthenticated,
                                accountKey = auth.accountKey()
                            )
                        }
                        .distinctUntilChanged()
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Failed to observe Trakt auth scope: ${error.message}")
                    initialScopeLoaded.complete(Unit)
                }
                .collect { current ->
                    handleAuthScopeChange(current)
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
        ensureFresh()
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
        ensureFresh()
        val current = getMembershipSnapshot(item).listMembership
        val desired = changes.desiredMembership
        val keys = (current.keys + desired.keys).distinct()

        keys.forEach { listKey ->
            val before = current[listKey] == true
            val after = desired[listKey] == true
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
        initialScopeLoaded.await()
        val mutationProfileId = activeProfileId
        val mutationAccountKey = activeAccountKey ?: loadedSnapshotAccountKey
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
            refresh(force = true, expectedProfileId = mutationProfileId, expectedAccountKey = mutationAccountKey)
            return
        }
        refreshMutex.withLock {
            if (!isSameMutationScope(mutationProfileId, mutationAccountKey)) return@withLock
            val current = snapshotState.value
            val hadBaseSnapshot = current.updatedAtMs > 0L
            val existingTabKeys = current.listTabs.map { it.key }.toSet()
            val nonDuplicateTabs = current.listTabs.filterNot { it.key == createdTab.key }
            val updatedTabs = nonDuplicateTabs + createdTab
            val updatedEntries = if (createdTab.key in existingTabKeys) {
                current.entriesByList
            } else {
                current.entriesByList + (createdTab.key to emptyList())
            }
            val updatedSnapshot = rebuildSnapshot(updatedTabs, updatedEntries)
            snapshotState.value = updatedSnapshot
            if (hadBaseSnapshot) {
                persistSnapshot(mutationProfileId, activeAccountKey ?: mutationAccountKey, updatedSnapshot)
            }
        }
    }

    suspend fun updatePersonalList(
        listId: String,
        name: String,
        description: String?,
        privacy: LibraryListPrivacy
    ) {
        initialScopeLoaded.await()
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
        initialScopeLoaded.await()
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
        initialScopeLoaded.await()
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
        initialScopeLoaded.await()
        refresh(force = true)
    }

    private suspend fun handleAuthScopeChange(current: LibraryAuthScope) {
        val wasInitialized = hasInitializedScope
        val previousProfileId = activeProfileId
        val wasAuthenticated = activeAuthenticated
        val previousSnapshotAccountKey = loadedSnapshotAccountKey

        hasInitializedScope = true
        activeProfileId = current.profileId
        activeAuthenticated = current.authenticated
        activeAccountKey = current.accountKey

        if (!current.authenticated) {
            profileRefreshJob?.cancel()
            profileRefreshJob = null
            loadedSnapshotAccountKey = null
            resetProfileScopedState()
            lastPersistedContent = null
            libraryStore.clear(current.profileId)
            initialScopeLoaded.complete(Unit)
            return
        }

        val sameAuthenticatedProfile = wasInitialized && wasAuthenticated && previousProfileId == current.profileId
        val accountMismatch = previousSnapshotAccountKey != null &&
            current.accountKey != null &&
            previousSnapshotAccountKey != current.accountKey

        if (sameAuthenticatedProfile && !accountMismatch) {
            if (loadedSnapshotAccountKey == null && current.accountKey != null) {
                refreshMutex.withLock {
                    if (activeProfileId == current.profileId && activeAuthenticated && loadedSnapshotAccountKey == null) {
                        loadedSnapshotAccountKey = current.accountKey
                        val currentSnapshot = snapshotState.value
                        if (currentSnapshot.updatedAtMs > 0L) {
                            persistSnapshot(current.profileId, current.accountKey, currentSnapshot)
                        }
                    }
                }
            }
            initialScopeLoaded.complete(Unit)
            return
        }

        profileRefreshJob?.cancel()
        profileRefreshJob = null
        if (sameAuthenticatedProfile && accountMismatch) {
            loadedSnapshotAccountKey = null
            resetProfileScopedState()
            lastPersistedContent = null
            libraryStore.clear(current.profileId)
        } else {
            restoreDiskSnapshotForProfile(current)
        }
        initialScopeLoaded.complete(Unit)

        profileRefreshJob = scope.launch {
            refresh(
                force = false,
                expectedProfileId = current.profileId,
                expectedAccountKey = current.accountKey
            )
        }
    }

    private suspend fun restoreDiskSnapshotForProfile(current: LibraryAuthScope) {
        // Hold refreshMutex across clear -> read -> restore so concurrent ensureFreshAsync
        // calls cannot start a network fetch or overwrite fresh data with stale disk contents.
        refreshMutex.withLock {
            snapshotState.value = Snapshot()
            refreshingState.value = false
            lastRefreshAttemptMs = 0L
            loadedSnapshotAccountKey = null
            lastPersistedContent = null

            if (activeProfileId != current.profileId || !activeAuthenticated) return@withLock

            val cached = libraryStore.read(current.profileId)
            val incompatibleAccount = cached?.accountKey != null &&
                (current.accountKey == null || cached.accountKey != current.accountKey)
            if (cached?.accountKey != null && current.accountKey != null && cached.accountKey != current.accountKey) {
                libraryStore.clear(current.profileId)
            }
            val restored = if (cached != null && !incompatibleAccount) {
                restoreSnapshot(cached)
            } else {
                null
            }
            if (activeProfileId != current.profileId || !activeAuthenticated) return@withLock
            if (restored != null) {
                val resolvedAccountKey = cached?.accountKey ?: current.accountKey
                snapshotState.value = restored
                loadedSnapshotAccountKey = resolvedAccountKey
                lastPersistedContent = PersistedContentKey(
                    profileId = current.profileId,
                    accountKey = resolvedAccountKey,
                    listTabs = restored.listTabs,
                    entriesByList = restored.entriesByList
                )
            }
        }
    }

    private suspend fun resetProfileScopedState() {
        refreshMutex.withLock {
            snapshotState.value = Snapshot()
            refreshingState.value = false
            lastRefreshAttemptMs = 0L
        }
    }

    private fun ensureFreshAsync() {
        if (refreshingState.value) return
        val now = System.currentTimeMillis()
        if (lastRefreshAttemptMs > 0L && now - lastRefreshAttemptMs <= cacheTtlMs && snapshotState.value.updatedAtMs > 0L) return
        scope.launch { ensureFresh() }
    }

    suspend fun ensureFresh() {
        initialScopeLoaded.await()
        refresh(force = false)
    }

    internal fun shutdownForTest() {
        scope.cancel()
    }

    private suspend fun refresh(
        force: Boolean,
        expectedProfileId: Int = activeProfileId,
        expectedAccountKey: String? = activeAccountKey
    ): Boolean {
        if (!activeAuthenticated || activeProfileId != expectedProfileId) return false
        val now = System.currentTimeMillis()
        return refreshMutex.withLock {
            if (!activeAuthenticated || activeProfileId != expectedProfileId) {
                return@withLock false
            }
            if (!force && lastRefreshAttemptMs > 0L && now - lastRefreshAttemptMs <= cacheTtlMs && snapshotState.value.updatedAtMs > 0L) {
                return@withLock true
            }

            refreshingState.value = true
            try {
                val previous = snapshotState.value
                val refreshed = try {
                    fetchSnapshot()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    null
                }
                if (!activeAuthenticated || activeProfileId != expectedProfileId) {
                    return@withLock false
                }
                val attemptCompletedAt = System.currentTimeMillis()
                if (refreshed != null) {
                    val resolvedAccountKey = activeAccountKey ?: expectedAccountKey ?: loadedSnapshotAccountKey
                    snapshotState.value = refreshed
                    loadedSnapshotAccountKey = resolvedAccountKey
                    lastRefreshAttemptMs = attemptCompletedAt
                    persistSnapshot(expectedProfileId, resolvedAccountKey, refreshed)
                    true
                } else {
                    snapshotState.value = previous
                    if (previous.updatedAtMs > 0L) {
                        lastRefreshAttemptMs = attemptCompletedAt
                    }
                    false
                }
            } finally {
                refreshingState.value = false
            }
        }
    }

    private suspend fun performOptimisticMutation(
        optimistic: (Snapshot) -> Snapshot,
        mutation: suspend () -> Unit
    ) {
        val mutationProfileId = activeProfileId
        val mutationAccountKey = activeAccountKey ?: loadedSnapshotAccountKey
        val before = snapshotState.value
        val optimisticSnapshot = optimistic(before)
        snapshotState.value = optimisticSnapshot
        try {
            mutation()
        } catch (error: Throwable) {
            if (isSameMutationScope(mutationProfileId, mutationAccountKey)) {
                snapshotState.value = before
            }
            throw error
        }
        refreshMutex.withLock {
            if (!isSameMutationScope(mutationProfileId, mutationAccountKey)) return@withLock
            if (before.updatedAtMs == 0L) return@withLock
            persistSnapshot(
                profileId = mutationProfileId,
                accountKey = activeAccountKey ?: mutationAccountKey,
                snapshot = snapshotState.value
            )
        }
    }

    private fun isSameMutationScope(expectedProfileId: Int, expectedAccountKey: String?): Boolean {
        if (!activeAuthenticated || activeProfileId != expectedProfileId) return false
        val currentKey = activeAccountKey ?: loadedSnapshotAccountKey
        return expectedAccountKey == null || currentKey == null || currentKey == expectedAccountKey
    }

    private suspend fun persistSnapshot(
        profileId: Int,
        accountKey: String?,
        snapshot: Snapshot
    ) {
        if (!activeAuthenticated || activeProfileId != profileId) return
        val contentKey = PersistedContentKey(
            profileId = profileId,
            accountKey = accountKey,
            listTabs = snapshot.listTabs,
            entriesByList = snapshot.entriesByList
        )
        if (lastPersistedContent == contentKey) return
        libraryStore.write(
            profileId = profileId,
            snapshot = TraktLibraryDiskSnapshot(
                version = TraktLibraryStore.CURRENT_VERSION,
                accountKey = accountKey,
                updatedAtMs = snapshot.updatedAtMs,
                listTabs = snapshot.listTabs.map(CachedTraktListTab::fromDomain),
                entriesByList = snapshot.entriesByList.mapValues { (_, entries) ->
                    entries.map(CachedTraktLibraryEntry::fromDomain)
                }
            )
        )
        if (activeAuthenticated && activeProfileId == profileId) {
            lastPersistedContent = contentKey
        }
    }

    private fun restoreSnapshot(disk: TraktLibraryDiskSnapshot): Snapshot {
        val watchlistTitle = runCatching {
            appContext.getString(R.string.library_watchlist)
        }.getOrNull()
        val tabs = disk.listTabs.map { it.toDomain(watchlistTitleOverride = watchlistTitle) }
        val entriesByList = disk.entriesByList.mapValues { (_, entries) ->
            entries.map(CachedTraktLibraryEntry::toDomain)
        }
        return rebuildSnapshot(
            tabs = tabs,
            rawEntriesByList = entriesByList,
            updatedAtMs = disk.updatedAtMs
        )
    }

    private fun TraktAuthState.accountKey(): String? =
        userSlug?.trim()?.takeIf { it.isNotEmpty() }
            ?: username?.trim()?.takeIf { it.isNotEmpty() }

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
        val membership = mutableMapOf<String, MutableSet<String>>()
        rawEntriesByList.forEach { (listKey, entries) ->
            entries.forEach { entry ->
                val lists = membership.getOrPut(contentKey(entry.id, entry.type)) { mutableSetOf() }
                lists.add(listKey)
                for (alias in allContentKeys(entry)) {
                    membership.getOrPut(alias) { mutableSetOf() }.add(listKey)
                }
            }
        }

        val allEntriesByContent = linkedMapOf<String, LibraryEntry>()
        rawEntriesByList.values.flatten()
            .sortedByDescending { it.listedAt }
            .forEach { entry ->
                val key = contentKey(entry.id, entry.type)
                allEntriesByContent[key] = entry.copy(listKeys = membership[key].orEmpty())
            }

        val entriesByList = rawEntriesByList.mapValues { (_, entries) ->
            entries.map { entry ->
                val key = contentKey(entry.id, entry.type)
                entry.copy(listKeys = membership[key].orEmpty())
            }
        }

        return Snapshot(
            listTabs = tabs,
            entriesByList = entriesByList,
            allEntries = allEntriesByContent.values.sortedByDescending { it.listedAt },
            membershipByContent = membership.mapValues { it.value.toSet() },
            updatedAtMs = updatedAtMs
        )
    }

    private suspend fun fetchSnapshot(): Snapshot {
        val watchlistEntries = fetchWatchlistEntries()

        val personalLists = fetchPersonalLists()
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

        val membership = mutableMapOf<String, MutableSet<String>>()
        rawEntriesByList.forEach { (listKey, entries) ->
            entries.forEach { entry ->
                val primaryKey = contentKey(entry.id, entry.type)
                membership.getOrPut(primaryKey) { mutableSetOf() }.add(listKey)
                for (alias in allContentKeys(entry)) {
                    membership.getOrPut(alias) { mutableSetOf() }.add(listKey)
                }
            }
        }

        val allEntriesByContent = linkedMapOf<String, LibraryEntry>()
        rawEntriesByList.values.flatten()
            .sortedByDescending { it.listedAt }
            .forEach { entry ->
                val key = contentKey(entry.id, entry.type)
                allEntriesByContent[key] = entry
            }

        val allEntries = allEntriesByContent.map { (key, entry) ->
            entry.copy(listKeys = membership[key].orEmpty())
        }.sortedByDescending { it.listedAt }

        val entriesByList = rawEntriesByList.mapValues { (_, entries) ->
            entries.map { entry ->
                entry.copy(listKeys = membership[contentKey(entry.id, entry.type)].orEmpty())
            }
        }

        return Snapshot(
            listTabs = tabs,
            entriesByList = entriesByList,
            allEntries = allEntries,
            membershipByContent = membership.mapValues { it.value.toSet() },
            updatedAtMs = System.currentTimeMillis()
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
        val entriesByList: Map<String, List<LibraryEntry>>
    )

    private suspend fun fetchPersonalLists(): PersonalListFetchResult {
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

        val tabs = personal.mapNotNull { mapListTab(it) }
        val entriesByList = coroutineScope {
            val semaphore = Semaphore(listFetchConcurrency)
            tabs.map { tab ->
                async {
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
            entriesByList = entriesByList
        )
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
            poster = images.traktBestPosterUrl(),
            background = images.traktBestBackdropUrl(),
            logo = images.traktBestLogoUrl(),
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

    private fun allContentKeys(entry: LibraryEntry): Set<String> {
        val type = normalizeItemType(entry.type)
        val keys = mutableSetOf(contentKey(entry.id, entry.type))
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
        private const val TAG = "TraktLibraryService"
    }
}
