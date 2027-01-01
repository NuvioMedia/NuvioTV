package com.nuvio.tv.data.mdblist

import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MdbListHistoryService @Inject constructor(
    private val api: MdbListApiClient,
    private val sync: MdbListSyncRepository
) {
    suspend fun add(scope: MdbListAuthScope, items: Collection<TrackingHistoryItem>): TrackingMutationResult =
        change(scope, items.toList(), remove = false)

    suspend fun addMissing(scope: MdbListAuthScope, items: Collection<TrackingHistoryItem>): TrackingMutationResult {
        if (items.size < 2) return add(scope, items)
        sync.refresh(TrackingRefreshIntent.AUTOMATIC)
        val snapshot = sync.ensureLoaded() ?: return add(scope, items)
        val projection = sync.currentProjection().takeIf { it !== MdbListProgressProjection.Empty }
        val index = projection?.mediaIndex ?: MdbListMediaIndex(snapshot)
        val missing = items.filterNot { item ->
            val target = snapshot.mutationTarget(item.media, projection, index) ?: return@filterNot false
            snapshot.watched.any(target::matches) && snapshot.playback.none(target::covers)
        }
        if (missing.isEmpty()) return TrackingMutationResult(0)
        return add(scope, missing)
    }

    suspend fun remove(scope: MdbListAuthScope, items: Collection<TrackingMediaReference>): TrackingMutationResult =
        change(scope, items.map { TrackingHistoryItem(it) }, remove = true)

    private suspend fun change(
        scope: MdbListAuthScope,
        items: List<TrackingHistoryItem>,
        remove: Boolean
    ): TrackingMutationResult {
        var failed = 0
        val resolvable = items.filter { item -> item.media.ids.toMdbListIds() != null }
        failed += items.size - resolvable.size
        for (batch in resolvable.chunked(100)) {
            val result = sync.write(scope, setOf(MdbListSyncBucket.WATCHED)) { snapshot ->
                val projection = sync.currentProjection().takeIf { it !== MdbListProgressProjection.Empty }
                val index = projection?.mediaIndex ?: MdbListMediaIndex(snapshot)
                val mapped = batch.mapNotNull { item ->
                    snapshot.mutationTarget(item.media, projection, index)?.let { target ->
                        MdbListHistoryChange(target, if (remove) null else Instant.ofEpochMilli(
                            item.watchedAtEpochMs ?: System.currentTimeMillis()
                        ).toString())
                    }
                }
                val changes = mapped.distinctBy { it.target.key }
                if (changes.isEmpty()) return@write snapshot to TrackingMutationResult(batch.size, batch.size)
                val response = api.post(
                    if (remove) "/sync/watched/remove" else "/sync/watched",
                    mdbListHistoryPayload(changes), scope,
                    query = if (remove) emptyMap() else mapOf("report_added" to "true")
                )
                val receipt = decodeMdbListHistoryReceipt(response.body, changes, remove)
                val watched = if (remove && receipt.complete) {
                    snapshot.watched.filterNot { record -> changes.any { change ->
                        change.target.matches(record) || change.target.type == MdbListItemType.SHOW &&
                            record.type != MdbListItemType.MOVIE && change.target.media.ids.matches(record.media.ids)
                    } }
                } else {
                    val confirmedTargets = receipt.confirmed.map { record ->
                        MdbListMutationTarget(record.type, record.media, record.season, record.episode,
                            record.episodeTitle, record.episodeTmdbId, record.episodeTvdbId)
                    }
                    snapshot.watched.filterNot { record -> confirmedTargets.any { it.matches(record) } } + receipt.confirmed
                }
                val playback = if (remove) snapshot.playback else snapshot.playback.filterNot { session ->
                    changes.any { change -> change.target.covers(session) }
                }
                val next = snapshot.copy(
                    watched = watched,
                    playback = playback,
                    invalidatedBuckets = snapshot.invalidatedBuckets +
                        (if (receipt.needsSnapshot) setOf(MdbListSyncBucket.WATCHED) else emptySet()) +
                        (if (playback.size != snapshot.playback.size) setOf(MdbListSyncBucket.PLAYBACK) else emptySet())
                ).normalizeMedia()
                next to TrackingMutationResult(
                    attemptedCount = batch.size,
                    notFoundCount = (batch.size - mapped.size + receipt.notFoundCount).coerceAtMost(batch.size)
                )
            }
            failed += result.notFoundCount
        }
        if (sync.currentSnapshot()?.invalidatedBuckets?.isNotEmpty() == true) sync.refreshAsync(TrackingRefreshIntent.INVALIDATED)
        return TrackingMutationResult(items.size, failed)
    }
}

internal fun MdbListMutationTarget.covers(session: MdbListPlayback): Boolean = when (type) {
    MdbListItemType.SHOW -> session.type == MdbListItemType.EPISODE &&
        media.ids.matches(session.media.ids) && (season == null || season == session.season)
    MdbListItemType.EPISODE -> session.type == MdbListItemType.EPISODE && media.ids.matches(session.media.ids) && (
        (episodeTmdbId != null && episodeTmdbId == session.episodeTmdbId) ||
            (episodeTvdbId != null && episodeTvdbId == session.episodeTvdbId) ||
            (season == session.season && episode == session.episode)
        )
    else -> matches(session)
}
