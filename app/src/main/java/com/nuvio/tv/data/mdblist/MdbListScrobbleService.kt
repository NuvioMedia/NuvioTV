package com.nuvio.tv.data.mdblist

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MdbListScrobbleService @Inject constructor(
    private val api: MdbListApiClient,
    private val sync: MdbListSyncRepository
) {
    suspend fun scrobble(
        scope: MdbListAuthScope,
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
        completionThresholdPercent: Int = MdbListProgressProjection.COMPLETION_PERCENT.toInt()
    ): Boolean {
        if (!event.progressPercent.isFinite() || event.media.ids.toMdbListIds() == null) return false
        return sync.write(scope, setOf(MdbListSyncBucket.WATCHED, MdbListSyncBucket.PLAYBACK)) { snapshot ->
            val projection = sync.currentProjection().takeIf { it !== MdbListProgressProjection.Empty }
            val target = snapshot.mutationTarget(event.media, projection) ?: return@write snapshot to false
            if (target.type == MdbListItemType.SHOW || !target.scrobbleCoordinatesResolved) return@write snapshot to false
            val progress = event.progressPercent.coerceIn(0.0, 100.0)
            val nowEpochMs = System.currentTimeMillis()
            val response = try {
                api.post(
                    "/v2/scrobble/${action.wireValue}",
                    target.scrobbleBody(progress).withScrobbleApp().toString(),
                    scope,
                    query = mapOf(MDBLIST_MIN_PROGRESS_QUERY_KEY to completionThresholdPercent.toString())
                )
            } catch (error: MdbListApiException) {
                if (error.status != 409 || action != TrackingScrobbleAction.STOP) throw error
                val receipt = MdbListScrobbleReceipt(
                    target = target,
                    action = action,
                    progress = progress.toFloat(),
                    timestamp = Instant.ofEpochMilli(nowEpochMs).toString(),
                    playbackId = null,
                    completionPercent = completionThresholdPercent.toFloat(),
                    serverAction = "scrobble"
                )
                return@write snapshot.applyScrobble(receipt, projection?.mediaIndex) to true
            }
            val receipt = decodeMdbListScrobbleReceipt(
                response, target, action, nowEpochMs, completionThresholdPercent.toFloat()
            )
            snapshot.applyScrobble(receipt, projection?.mediaIndex) to true
        }
    }

    suspend fun clear(scope: MdbListAuthScope, contentId: String, season: Int?, episode: Int?) {
        sync.ensureLoaded()
        val sessions = sync.currentSnapshot()?.playback.orEmpty().filter { session ->
            contentId in session.media.ids.aliases() &&
                (season == null || episode == null || session.season == season && session.episode == episode)
        }
        for (session in sessions) {
            sync.write(scope, setOf(MdbListSyncBucket.PLAYBACK)) { snapshot ->
                val target = MdbListMutationTarget(session.type, session.media, session.season, session.episode)
                try {
                    val response = api.post("/scrobble/clear", target.scrobbleBody().toString(), scope)
                    val body = mdbListResponseElement(response.body).objectValue()
                    if (body.text("action") != "clear" || body.flag("deleted") == null) throw MdbListDecodingException()
                } catch (error: MdbListApiException) {
                    if (error.status != 404) throw error
                }
                snapshot.copy(playback = snapshot.playback.filterNot(target::matches)) to Unit
            }
        }
    }
}

internal const val MDBLIST_MIN_PROGRESS_QUERY_KEY = "min_progress"
internal const val MDBLIST_SCROBBLE_APP_NAME = "NuvioTV"

private fun JsonObject.withScrobbleApp(): JsonObject = JsonObject(
    this + mapOf(
        "app_name" to JsonPrimitive(MDBLIST_SCROBBLE_APP_NAME),
        "app_version" to JsonPrimitive(BuildConfig.VERSION_NAME.ifBlank { "dev" })
    )
)
