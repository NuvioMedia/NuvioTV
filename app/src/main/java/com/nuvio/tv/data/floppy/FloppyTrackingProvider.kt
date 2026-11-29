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
import java.time.Instant
import kotlin.math.roundToLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.JsonObject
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
    private val api: FloppyApiClient
) : TrackingScrobbler {
    override val providerId = TrackingProviderId.FLOPPY

    /** Floppy only: a seek becomes a stop and a start, so Now Playing and the resume point follow it. */
    override val seekScrobblePolicy = TrackingSeekScrobblePolicy.STOP_AND_RESTART

    private val eventIds = FloppyEventIds()

    override suspend fun scrobble(action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated) return
        if (action == TrackingScrobbleAction.START) eventIds.opened(event.media)
        val body = floppyScrobbleBody(action, event) { completed -> eventIds.forStop(event.media, completed) }
            ?: return
        api.scrobble(scope, body)
    }
}

/** Manual marks and unmarks travel through the same scrobble endpoint as playback. */
@Singleton
class FloppyTrackingHistoryWriter @Inject constructor(
    private val auth: FloppyAuthStore,
    private val api: FloppyApiClient
) : TrackingHistoryWriter {
    override val providerId = TrackingProviderId.FLOPPY

    override suspend fun addToHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated || scope.profileId != profileId) return TrackingMutationResult(0)
        val bodies = items
            .filterNot(TrackingHistoryItem::isWholeSeriesMark)
            .mapNotNull(::floppyManualMarkBody)
        return send(scope, bodies)
    }

    override suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>
    ): TrackingMutationResult {
        val scope = auth.scope()
        if (!auth.state.value.isAuthenticated || scope.profileId != profileId) return TrackingMutationResult(0)
        return send(scope, items.mapNotNull(::floppyUnwatchBody))
    }

    private suspend fun send(
        scope: FloppyAuthScope,
        bodies: List<JsonObject>
    ): TrackingMutationResult {
        var notFound = 0
        bodies.forEach { body ->
            try {
                api.scrobble(scope, body)
            } catch (error: CancellationException) {
                throw error
            } catch (error: FloppyApiException) {
                if (error.status != 404) throw error
                notFound++
            }
        }
        return TrackingMutationResult(attemptedCount = bodies.size, notFoundCount = notFound)
    }
}

/**
 * NuvioTV's own watched mark (`WatchProgress.COMPLETED_THRESHOLD`, 90%). A stop below it stays In
 * Progress in Floppy, so the app's Continue Watching and Floppy agree and finishing later is not a
 * second play. Written as a literal because 0.90f widened to a Double falls just short of 90.
 */
internal const val FLOPPY_COMPLETED_PERCENT = 90.0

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
 * seek. A stop also carries an explicit `completed` flag, and [eventId] when it is a stop.
 */
internal fun floppyScrobbleBody(
    action: TrackingScrobbleAction,
    event: TrackingScrobbleEvent,
    eventId: ((completed: Boolean) -> String)? = null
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
        put("progress_percent", (percent * 100.0).roundToLong() / 100.0)
        val duration = event.durationSeconds?.takeIf { it > 0L }
        val position = event.positionSeconds?.takeIf { it >= 0L }
        if (duration != null && position != null) {
            put("duration_seconds", duration)
            put("position_seconds", position.coerceAtMost(duration))
        }
        if (effective == TrackingScrobbleAction.STOP) {
            val completed = percent >= FLOPPY_COMPLETED_PERCENT
            put("completed", completed)
            eventId?.let { put("client_event_id", it(completed)) }
        }
    }
}

/** A mark is a completed stop by hand, so it adds a play instead of inventing a duration. */
internal fun floppyManualMarkBody(item: TrackingHistoryItem): JsonObject? = buildJsonObject {
    put("action", TrackingScrobbleAction.STOP.wireValue)
    if (!putMedia(item.media)) return null
    put("completed", true)
    put("manual", true)
    item.watchedAtEpochMs?.let { put("played_at", Instant.ofEpochMilli(it).toString()) }
    val watchedAt = item.watchedAtEpochMs?.let { "-$it" }.orEmpty()
    // A season is marked in one batch with one timestamp: the episode keeps each id distinct.
    put("client_event_id", "nuvio-mark-${item.media.stableKey}${episodeSuffix(item.media)}$watchedAt".take(200))
}

/** Unwatch retracts the play this client recorded, using the same identity a mark uses. */
internal fun floppyUnwatchBody(
    media: TrackingMediaReference,
    requestedAtEpochMs: Long = System.currentTimeMillis()
): JsonObject? = buildJsonObject {
    put("action", "unwatch")
    if (!putMedia(media)) return null
    put("client_event_id", "nuvio-unmark-${media.stableKey}${episodeSuffix(media)}-$requestedAtEpochMs".take(200))
}

private fun episodeSuffix(media: TrackingMediaReference): String =
    media.episode?.takeIf { media.kind != TrackingMediaKind.MOVIE }?.let { "-s${it.season}e${it.number}" }.orEmpty()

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
