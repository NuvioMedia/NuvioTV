package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingLibraryProvider
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * Floppy as a Library Source: the user's saved (Planning) titles, read-only. It has no list manager
 * and no sorter because Floppy custom lists, Discover and collection ownership are separate things.
 */
@Singleton
class FloppyTrackingLibraryProvider @Inject constructor(
    private val service: FloppyLibraryService
) : TrackingLibraryProvider {
    override val providerId = TrackingProviderId.FLOPPY
    override val isAuthenticated = service.isAuthenticated
    override val isRefreshing = service.isRefreshing
    override val items = service.items
    override val tabs = service.tabs

    override fun recognizesListKey(key: String): Boolean = key == FLOPPY_LIBRARY_PLANNING_KEY

    override fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> =
        service.observeMembership(itemId, itemType)

    override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean> =
        currentMembership + (FLOPPY_LIBRARY_PLANNING_KEY to (currentMembership[FLOPPY_LIBRARY_PLANNING_KEY] != true))

    override suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot =
        service.getMembershipSnapshot(item)

    override suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        destructiveRemovalConfirmed: Boolean
    ) = service.applyMembershipChanges(item, changes)

    override suspend fun refresh(intent: TrackingRefreshIntent) = service.refresh(intent)
}
