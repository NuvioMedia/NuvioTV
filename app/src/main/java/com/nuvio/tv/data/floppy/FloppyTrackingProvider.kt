package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingCapability
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingProvider
import com.nuvio.tv.core.tracking.TrackingProviderDescriptor
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.TrackingScrobbler
import com.nuvio.tv.core.tracking.TrackingSeekScrobblePolicy
import com.nuvio.tv.data.local.TraktSettingsDataStore
import android.util.Log
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Floppy receives playback events and the user's manual watched and unwatched changes. */
@Singleton
class FloppyTrackingProvider @Inject constructor(
    auth: FloppyAuthStore,
    override val scrobbler: FloppyTrackingScrobbler
) : TrackingProvider {
    override val descriptor = TrackingProviderDescriptor(
        TrackingProviderId.FLOPPY,
        "Floppy",
        setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.SCROBBLE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.WATCHED_WRITE
        )
    )

    override val isAuthenticated: StateFlow<Boolean> = auth.state
        .map { it.isAuthenticated }
        .stateIn(
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            SharingStarted.Eagerly,
            auth.state.value.isAuthenticated
        )
}

@Singleton
class FloppyTrackingScrobbler @Inject constructor(
    private val auth: FloppyAuthStore,
    private val api: FloppyApiClient,
    private val settingsDataStore: TraktSettingsDataStore
) : TrackingScrobbler {
    override val providerId = TrackingProviderId.FLOPPY

    /** Floppy only: a seek becomes a stop and a start, so Now Playing and the resume point follow it. */
    override val seekScrobblePolicy = TrackingSeekScrobblePolicy.STOP_AND_RESTART

    private val eventIds = FloppyEventIds()

    override suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated) return
        if (action == TrackingScrobbleAction.START) eventIds.opened(event.media)
        val completionThresholdPercent = floppyCompletionThresholdPercent(
            userThresholdPercent = settingsDataStore.floppyWatchedThresholdPercent.first(),
            contentEndPercent = event.contentEndPercent
        )
        val body = floppyScrobbleBody(
            action = action,
            event = event,
            eventId = { completed -> eventIds.forStop(event.media, completed) },
            completionThresholdPercent = completionThresholdPercent
        ) ?: return
        val query = if (body["action"]?.jsonPrimitive?.content == TrackingScrobbleAction.STOP.wireValue) {
            floppyScrobbleQuery(completionThresholdPercent)
        } else {
            emptyMap()
        }
        api.scrobble(scope, body, query)
    }
}

/** Manual marks and unmarks travel through the same scrobble endpoint as playback. */
@Singleton
class FloppyTrackingHistoryWriter @Inject constructor(
    private val auth: FloppyAuthStore,
    private val api: FloppyApiClient
) : TrackingHistoryWriter {
    override val providerId = TrackingProviderId.FLOPPY

    /** Floppy has no watch progress provider, so manual marks are let through whenever it is connected. */
    override val isConnected: Flow<Boolean> = auth.state.map { it.isAuthenticated }

    override suspend fun addToHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated || scope.profileId != profileId) return TrackingMutationResult(0)
        val operationId = UUID.randomUUID().toString()
        val bodies = items
            .filterNot(TrackingHistoryItem::isWholeSeriesMark)
            .mapNotNull { floppyManualMarkBody(it, operationId) }
        return send(scope, bodies)
    }

    override suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>
    ): TrackingMutationResult = removeWatchedFromHistory(profileId, items.map { TrackingHistoryItem(it) })

    /** The mark time becomes `played_at`, so Floppy retracts that viewing and no other. */
    override suspend fun removeWatchedFromHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated || scope.profileId != profileId) return TrackingMutationResult(0)
        val operationId = UUID.randomUUID().toString()
        return send(scope, items.mapNotNull { floppyUnwatchBody(it.media, operationId, it.watchedAtEpochMs) })
    }

    /**
     * Sends every body even when one fails: a 404 is counted, a transient failure (network, 429,
     * 5xx) is retried with the same body and so the same `client_event_id`, and anything else is
     * kept aside. Failures are reported together once the whole batch was attempted.
     */
    private suspend fun send(
        scope: FloppyAuthScope,
        bodies: List<JsonObject>
    ): TrackingMutationResult {
        var notFound = 0
        var notRetracted = 0
        val failures = mutableListOf<Exception>()
        bodies.forEach { body ->
            var attempt = 0
            while (true) {
                try {
                    val response = api.scrobble(scope, body)
                    if (body["action"]?.jsonPrimitive?.content == "unwatch" && !retracted(response)) notRetracted++
                    break
                } catch (error: CancellationException) {
                    throw error
                } catch (error: FloppyApiException) {
                    if (error.status == 404) {
                        notFound++
                        break
                    }
                    if (isTransient(error) && ++attempt < MAX_ATTEMPTS) continue
                    failures += error
                    break
                } catch (error: IOException) {
                    if (++attempt < MAX_ATTEMPTS) continue
                    failures += error
                    break
                }
            }
        }
        if (notRetracted > 0) Log.w("FloppyHistoryWriter", "Floppy found no matching viewing for $notRetracted unwatch request(s)")
        if (failures.isNotEmpty()) throw FloppyBatchException(bodies.size, failures)
        return TrackingMutationResult(attemptedCount = bodies.size, notFoundCount = notFound)
    }

    /** Status 0 is a network failure; 429 and 5xx are the server asking to be tried again. */
    private fun isTransient(error: FloppyApiException) =
        error.status == 0 || error.status == 429 || error.status >= 500

    /** Floppy answers 200 either way; `retracted: false` means no viewing matched the request. */
    private fun retracted(response: FloppyHttpResponse): Boolean = runCatching {
        Json.parseToJsonElement(response.body).jsonObject["retracted"]?.jsonPrimitive?.booleanOrNull
    }.getOrNull() != false

    private companion object {
        const val MAX_ATTEMPTS = 2
    }
}

/** Some items of a manual mark or unmark batch could not be delivered; the others were. */
class FloppyBatchException(
    val attempted: Int,
    val failures: List<Exception>
) : IOException("Floppy rejected ${failures.size} of $attempted manual changes", failures.firstOrNull())

/**
 * Floppy tracks any stop as In Progress, and a skim is not worth an entry. Below 1% (also
 * NuvioTV's own cut-off for a seek) a stop is sent as a pause: it keeps the Now Playing card
 * honest and its expiry clears it, without creating an entry or a watch.
 */
internal const val FLOPPY_MIN_STOP_PERCENT = 1.0

/**
 * Builds the body of `POST /api/v1/scrobble/`, or null when the event cannot be matched to a
 * movie or episode by id (Floppy never guesses by title, so there is nothing useful to send).
 *
 * Every event carries `progress_percent`, plus the absolute position and duration when the
 * player knew them, so Floppy places Now Playing and the resume point at the right spot after a
 * seek. A stop also carries an explicit `completed` flag computed from the same threshold sent
 * as `min_progress`, and [eventId] when it is a stop.
 */
internal fun floppyScrobbleBody(
    action: TrackingScrobbleAction,
    event: TrackingScrobbleEvent,
    eventId: ((completed: Boolean) -> String)? = null,
    completionThresholdPercent: Double = FLOPPY_DEFAULT_WATCHED_THRESHOLD_PERCENT.toDouble()
): JsonObject? {
    val percent = event.progressPercent.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: return null
    val effective = if (action == TrackingScrobbleAction.STOP && percent < FLOPPY_MIN_STOP_PERCENT) {
        TrackingScrobbleAction.PAUSE
    } else {
        action
    }

    return buildJsonObject {
        put("action", effective.wireValue)
        if (!putMedia(event.media)) return null
        val sentPercent = (percent * 100.0).roundToLong() / 100.0
        put("progress_percent", sentPercent)
        val duration = event.durationSeconds?.takeIf { it > 0L }
        val position = event.positionSeconds?.takeIf { it >= 0L }
        if (duration != null && position != null) {
            put("duration_seconds", duration)
            put("position_seconds", position.coerceAtMost(duration))
        }
        if (effective == TrackingScrobbleAction.STOP) {
            val completed = sentPercent >= completionThresholdPercent
            put("completed", completed)
            eventId?.let { put("client_event_id", it(completed)) }
        }
    }
}

/** Identity of one movie or episode inside a `client_event_id`, so a season never shares one id. */
private fun mediaEventKey(media: TrackingMediaReference): String {
    val episode = media.episode ?: return media.stableKey
    return "${media.stableKey}-s${episode.season ?: 0}e${episode.number}"
}

/**
 * A mark is a completed stop by hand, so it adds a play instead of inventing a duration. The
 * `client_event_id` names the title, the episode and when it was marked (or [operationId] when no
 * time is known), so a retry repeats it while every episode of a season batch gets its own.
 */
internal fun floppyManualMarkBody(item: TrackingHistoryItem, operationId: String): JsonObject? = buildJsonObject {
    put("action", TrackingScrobbleAction.STOP.wireValue)
    if (!putMedia(item.media)) return null
    put("completed", true)
    put("manual", true)
    item.watchedAtEpochMs?.let { put("played_at", Instant.ofEpochMilli(it).toString()) }
    val watchedKey = item.watchedAtEpochMs?.toString() ?: operationId
    put("client_event_id", "nuvio-mark-${mediaEventKey(item.media)}-$watchedKey".take(200))
}

/**
 * Unwatch retracts the play this client recorded, using the same identity a mark uses. A series
 * without an episode is refused so an unmark can never land on an unrelated film.
 */
internal fun floppyUnwatchBody(
    media: TrackingMediaReference,
    operationId: String,
    playedAtEpochMs: Long? = null
): JsonObject? = buildJsonObject {
    put("action", "unwatch")
    if (!putMedia(media)) return null
    // A movie with several viewings is only retracted when the viewing is named, by the same
    // `played_at` the completing mark used. Floppy answers 200 with `retracted` true or false.
    if (media.kind == TrackingMediaKind.MOVIE) {
        playedAtEpochMs?.let { put("played_at", Instant.ofEpochMilli(it).toString()) }
    }
    put("client_event_id", "nuvio-unmark-${mediaEventKey(media)}-$operationId".take(200))
}

private fun JsonObjectBuilder.putMedia(media: TrackingMediaReference): Boolean {
    val ids = media.ids
    val imdb = ids.imdb?.takeIf { IMDB_ID.matches(it) }
    val tmdb = ids.tmdb?.takeIf { it > 0L }
    val tvdb = ids.tvdb?.toLongOrNull()?.takeIf { it > 0L }
    if (imdb == null && tmdb == null && tvdb == null) return false

    val isMovie = media.kind == TrackingMediaKind.MOVIE
    val episode = media.episode.takeUnless { isMovie }
    if (!isMovie) {
        // An episode needs real coordinates, and TVDB-ordered numbering is not what Floppy resolves by.
        if (episode == null || episode.usesTvdbSeasonMapping) return false
        val season = episode.season ?: return false
        if (season < 0 || episode.number < 1) return false
    }

    put("media_type", if (isMovie) "movie" else "episode")
    put("ids", buildJsonObject {
        imdb?.let { put("imdb", it) }
        tmdb?.let { put("tmdb", it.toString()) }
        tvdb?.let { put("tvdb", it.toString()) }
        ids.anidb?.takeIf { it > 0L && !isMovie }?.let { put("anidb", it.toString()) }
    })
    if (isMovie) {
        media.title?.let { put("title", it) }
    } else if (episode != null) {
        media.title?.let { put("series_title", it) }
        episode.title?.let { put("title", it) }
        put("season_number", requireNotNull(episode.season))
        put("episode_number", episode.number)
    }
    return true
}

private val IMDB_ID = Regex("tt[0-9]+")
