package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.data.mediaserver.ServerItemRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncReducerTest {
    @Test
    fun deletingFinalItemCreatesExplicitDeleteMutation() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("item")),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.deleteLocal(
            state = state,
            contentId = "item",
            contentType = "movie"
        )

        assertTrue(result.items.isEmpty())
        assertTrue(result.pendingUpsertKeys.isEmpty())
        assertEquals(listOf("item"), result.pendingDeleteKeys.map { it.contentId })
    }

    @Test
    fun snapshotOverlaysPendingMutationsOnRemoteState() {
        val localChanged = libraryItem("changed", addedAt = 30L)
        val state = LibrarySyncState(
            items = listOf(localChanged),
            pendingUpsertKeys = listOf(localChanged.toLibrarySyncKey()),
            pendingDeleteKeys = listOf(
                LibrarySyncKey(contentId = "deleted", contentType = "movie")
            ),
            deltaInitialized = false,
            mutationRevision = 2L
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = listOf(
                libraryItem("changed", addedAt = 10L),
                libraryItem("kept", addedAt = 20L),
                libraryItem("deleted", addedAt = 15L)
            ),
            cursorEventId = 8L
        )

        assertEquals(
            setOf("changed", "kept"),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertEquals(30L, result.state.items.first { it.id == "changed" }.addedAt)
        assertEquals(8L, result.state.deltaCursorEventId)
        assertTrue(result.preservedLocalItems)
    }

    @Test
    fun emptyLegacySnapshotQueuesEveryDesiredLocalItem() {
        val legacy = libraryItem("legacy")
        val newlyAdded = libraryItem("new")
        val state = LibrarySyncState(
            items = listOf(legacy, newlyAdded),
            pendingUpsertKeys = listOf(newlyAdded.toLibrarySyncKey()),
            deltaInitialized = false,
            mutationRevision = 1L
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = emptyList(),
            cursorEventId = 12L
        )

        assertEquals(
            setOf("legacy", "new"),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertEquals(
            setOf("legacy", "new"),
            result.state.pendingUpsertKeys.mapTo(mutableSetOf()) { it.contentId }
        )
        assertEquals(2L, result.state.mutationRevision)
        assertTrue(result.preservedLocalItems)
    }

    @Test
    fun deltaAppliesInEventOrderAndPreservesLocalLogo() {
        val existing = libraryItem("existing", logo = "local-logo")
        val remoteExisting = libraryItem("existing", addedAt = 2L)
        val added = libraryItem("added", addedAt = 3L)
        val state = LibrarySyncState(
            items = listOf(existing),
            deltaCursorEventId = 5L,
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applyDelta(
            state = state,
            events = listOf(
                LibraryDeltaEvent(7L, "upsert", added),
                LibraryDeltaEvent(6L, "upsert", remoteExisting)
            )
        )

        assertEquals(setOf("existing", "added"), result.state.items.map { it.id }.toSet())
        assertEquals("local-logo", result.state.items.first { it.id == "existing" }.logo)
        assertEquals(7L, result.state.deltaCursorEventId)
        assertEquals(2, result.appliedUpserts)
    }

    @Test
    fun deltaPreservesPendingLocalMutationAndAdvancesCursor() {
        val local = libraryItem("local", addedAt = 20L)
        val state = LibrarySyncState(
            items = listOf(local),
            deltaCursorEventId = 10L,
            deltaInitialized = true,
            pendingUpsertKeys = listOf(local.toLibrarySyncKey()),
            mutationRevision = 1L
        )

        val result = LibrarySyncReducer.applyDelta(
            state = state,
            events = listOf(
                LibraryDeltaEvent(11L, "delete", local)
            )
        )

        assertEquals(listOf("local"), result.state.items.map { it.id })
        assertEquals(11L, result.state.deltaCursorEventId)
        assertEquals(0, result.appliedDeletes)
    }

    @Test
    fun stalePushAcknowledgementCannotClearNewerMutation() {
        val first = LibrarySyncReducer.upsertLocal(
            state = LibrarySyncState(deltaInitialized = true),
            item = libraryItem("first"),
            nowEpochMs = 1L
        )
        val second = LibrarySyncReducer.upsertLocal(
            state = first,
            item = libraryItem("second"),
            nowEpochMs = 2L
        )

        val acknowledged = LibrarySyncReducer.acknowledgePush(
            state = second,
            expectedMutationRevision = first.mutationRevision
        )

        assertNull(acknowledged)
        assertEquals(2, second.pendingUpsertKeys.size)
    }

    @Test
    fun sanitizingPersistedDeleteKeepsItemRemoved() {
        val state = LibrarySyncReducer.sanitize(
            LibrarySyncState(
                items = listOf(libraryItem("item")),
                pendingDeleteKeys = listOf(
                    LibrarySyncKey(contentId = "item", contentType = "movie")
                )
            )
        )

        assertTrue(state.items.isEmpty())
        assertFalse(state.pendingDeleteKeys.isEmpty())
    }

    @Test
    fun snapshotKeepsLocalServerTitles() {
        val serverItem = libraryItem(ServerItemRef("c1", "42").encode())
        val state = LibrarySyncState(
            items = listOf(serverItem, libraryItem("gone")),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = listOf(libraryItem("remote")),
            cursorEventId = 3L
        )

        assertEquals(
            setOf("remote", serverItem.id),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertFalse(result.preservedLocalItems)
    }

    @Test
    fun addingAnItemStartsAsPlanToWatchStampedNow() {
        val result = LibrarySyncReducer.upsertLocal(LibrarySyncState(), libraryItem("new"), nowEpochMs = 50L)

        val stored = result.items.single()
        assertEquals(TrackingListStatus.PLAN_TO_WATCH, stored.status)
        assertEquals(50L, stored.statusUpdatedAt)
        assertEquals(listOf("new"), result.pendingUpsertKeys.map { it.contentId })
    }

    @Test
    fun addingWithAChosenStatusKeepsIt() {
        val result = LibrarySyncReducer.upsertLocal(
            LibrarySyncState(),
            libraryItem("new", status = TrackingListStatus.COMPLETED),
            nowEpochMs = 50L
        )

        assertEquals(TrackingListStatus.COMPLETED, result.items.single().status)
        assertEquals(50L, result.items.single().statusUpdatedAt)
    }

    @Test
    fun updatingAnItemWithoutAStatusKeepsTheSavedOne() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("show", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 10L)),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.upsertLocal(state, libraryItem("show", logo = "logo"), nowEpochMs = 50L)

        val stored = result.items.single()
        assertEquals("logo", stored.logo)
        assertEquals(TrackingListStatus.COMPLETED, stored.status)
        assertEquals(10L, stored.statusUpdatedAt)
    }

    @Test
    fun newerStatusChangeIsStoredAndQueued() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 10L)),
            deltaInitialized = true,
            mutationRevision = 4L
        )

        val result = LibrarySyncReducer.setStatusLocal(state, "show", "movie", TrackingListStatus.DROPPED, 20L)

        assertEquals(TrackingListStatus.DROPPED, result.items.single().status)
        assertEquals(20L, result.items.single().statusUpdatedAt)
        assertEquals(listOf("show"), result.pendingUpsertKeys.map { it.contentId })
        assertEquals(5L, result.mutationRevision)
    }

    @Test
    fun olderSameOrMissingStatusChangesAreIgnored() {
        val state = LibrarySyncReducer.sanitize(
            LibrarySyncState(
                items = listOf(libraryItem("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 10L)),
                deltaInitialized = true
            )
        )

        assertEquals(state, LibrarySyncReducer.setStatusLocal(state, "show", "movie", TrackingListStatus.DROPPED, 10L))
        assertEquals(state, LibrarySyncReducer.setStatusLocal(state, "show", "movie", TrackingListStatus.WATCHING, 30L))
        assertEquals(state, LibrarySyncReducer.setStatusLocal(state, "missing", "movie", TrackingListStatus.DROPPED, 30L))
    }

    @Test
    fun remoteEventWithoutStatusKeepsLocalStatus() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("show", status = TrackingListStatus.ON_HOLD, statusUpdatedAt = 5L)),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applyDelta(state, listOf(LibraryDeltaEvent(1L, "upsert", libraryItem("show"))))

        assertEquals(TrackingListStatus.ON_HOLD, result.state.items.single().status)
        assertEquals(5L, result.state.items.single().statusUpdatedAt)
    }

    @Test
    fun remoteStatusIsTakenWhenNothingIsPending() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("show", status = TrackingListStatus.ON_HOLD, statusUpdatedAt = 5L)),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applyDelta(
            state,
            listOf(LibraryDeltaEvent(1L, "upsert", libraryItem("show", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 3L)))
        )

        assertEquals(TrackingListStatus.COMPLETED, result.state.items.single().status)
        assertEquals(3L, result.state.items.single().statusUpdatedAt)
    }

    @Test
    fun pendingLocalItemTakesOnlyANewerRemoteStatus() {
        val pending = LibrarySyncReducer.setStatusLocal(
            LibrarySyncState(
                items = listOf(libraryItem("a", status = TrackingListStatus.WATCHING, statusUpdatedAt = 1L), libraryItem("b", status = TrackingListStatus.WATCHING, statusUpdatedAt = 1L)),
                deltaInitialized = true
            ).let { LibrarySyncReducer.setStatusLocal(it, "a", "movie", TrackingListStatus.DROPPED, 100L) },
            "b",
            "movie",
            TrackingListStatus.DROPPED,
            300L
        )

        val result = LibrarySyncReducer.applyDelta(
            pending,
            listOf(
                LibraryDeltaEvent(1L, "upsert", libraryItem("a", addedAt = 9L, status = TrackingListStatus.COMPLETED, statusUpdatedAt = 200L)),
                LibraryDeltaEvent(2L, "upsert", libraryItem("b", addedAt = 9L, status = TrackingListStatus.COMPLETED, statusUpdatedAt = 200L))
            )
        ).state

        val a = result.items.first { it.id == "a" }
        val b = result.items.first { it.id == "b" }
        assertEquals(TrackingListStatus.COMPLETED to 200L, a.status to a.statusUpdatedAt)
        assertEquals(1L, a.addedAt)
        assertEquals(TrackingListStatus.DROPPED to 300L, b.status to b.statusUpdatedAt)
        assertEquals(setOf("a", "b"), result.pendingUpsertKeys.mapTo(mutableSetOf()) { it.contentId })
    }

    @Test
    fun snapshotTakesNewerRemoteStatusForPendingItemAndMarksVersion() {
        val pending = LibrarySyncReducer.setStatusLocal(
            LibrarySyncState(
                items = listOf(libraryItem("a", status = TrackingListStatus.WATCHING, statusUpdatedAt = 1L)),
                deltaInitialized = true,
                snapshotVersion = 0
            ),
            "a",
            "movie",
            TrackingListStatus.DROPPED,
            100L
        )
        assertTrue(pending.needsSnapshot)

        val result = LibrarySyncReducer.applySnapshot(
            pending,
            listOf(libraryItem("a", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 200L)),
            cursorEventId = 4L
        ).state

        assertEquals(TrackingListStatus.COMPLETED to 200L, result.items.single().let { it.status to it.statusUpdatedAt })
        assertEquals(LIBRARY_SNAPSHOT_VERSION, result.snapshotVersion)
        assertFalse(result.needsSnapshot)
    }

    @Test
    fun snapshotFromAServerWithoutStatusesIsRetriedLater() {
        val state = LibrarySyncState(deltaInitialized = true, snapshotVersion = 0)

        val result = LibrarySyncReducer.applySnapshot(state, listOf(libraryItem("old-server")), cursorEventId = 2L).state

        assertEquals(0, result.snapshotVersion)
        assertTrue(result.needsSnapshot)
        assertEquals(listOf("old-server"), result.items.map { it.id })
    }

    private fun libraryItem(
        id: String,
        addedAt: Long = 1L,
        logo: String? = null,
        status: TrackingListStatus? = null,
        statusUpdatedAt: Long = 0L
    ): SavedLibraryItem {
        return SavedLibraryItem(
            id = id,
            type = "movie",
            name = id,
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            description = null,
            releaseInfo = null,
            imdbRating = null,
            genres = emptyList(),
            addonBaseUrl = null,
            logo = logo,
            addedAt = addedAt,
            status = status,
            statusUpdatedAt = statusUpdatedAt
        )
    }
}
