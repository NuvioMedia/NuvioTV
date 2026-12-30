package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.TrackingListStatus

data class LibraryStatusChange(
    val contentId: String,
    val contentType: String,
    val status: TrackingListStatus,
    val statusUpdatedAt: Long
)

object LibraryStatusRules {
    fun changes(
        items: List<SavedLibraryItem>,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesIds: Set<String>
    ): List<LibraryStatusChange> {
        if (items.isEmpty()) return emptyList()
        val progressById = progress.groupBy(WatchProgress::contentId)
        val watchedById = watched.groupBy(WatchedItem::contentId)
        return items.mapNotNull { item ->
            change(
                item = item,
                progress = progressById[item.id].orEmpty(),
                watched = watchedById[item.id].orEmpty(),
                isSeriesFullyWatched = item.id in fullyWatchedSeriesIds
            )
        }
    }

    fun initialStatus(
        item: SavedLibraryItem,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesIds: Set<String>
    ): TrackingListStatus =
        changes(
            items = listOf(item.copy(status = null, statusUpdatedAt = 0L)),
            progress = progress,
            watched = watched,
            fullyWatchedSeriesIds = fullyWatchedSeriesIds
        ).firstOrNull()?.status ?: TrackingListStatus.PLAN_TO_WATCH

    private fun change(
        item: SavedLibraryItem,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        isSeriesFullyWatched: Boolean
    ): LibraryStatusChange? {
        val isMovie = item.type.equals("movie", ignoreCase = true)
        if (!isMovie && !isSeriesLikeType(item.type)) return null

        val lastCompletedAt = maxOf(
            watched.maxOfOrNull(WatchedItem::watchedAt) ?: 0L,
            progress.filter { it.isCompleted() }.maxOfOrNull(WatchProgress::lastWatched) ?: 0L
        )
        val lastPlayedAt = progress.filter { it.isInProgress() }.maxOfOrNull(WatchProgress::lastWatched) ?: 0L
        val lastActivityAt = maxOf(lastCompletedAt, lastPlayedAt)
        if (lastActivityAt <= 0L) return null

        val target = when {
            isMovie -> TrackingListStatus.COMPLETED.takeIf { lastCompletedAt >= lastPlayedAt }
            isSeriesFullyWatched -> TrackingListStatus.COMPLETED
            else -> TrackingListStatus.WATCHING
        } ?: return null
        if (target == item.effectiveStatus) return null

        val statusUpdatedAt = when {
            lastActivityAt > item.statusUpdatedAt -> lastActivityAt
            lastActivityAt == item.statusUpdatedAt &&
                item.effectiveStatus == TrackingListStatus.WATCHING &&
                target == TrackingListStatus.COMPLETED -> lastActivityAt + 1L
            else -> return null
        }
        return LibraryStatusChange(item.id, item.type, target, statusUpdatedAt)
    }
}
