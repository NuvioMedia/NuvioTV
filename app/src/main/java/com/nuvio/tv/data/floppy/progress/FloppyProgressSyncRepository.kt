package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.core.tracking.TrackingRefreshGate
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.data.floppy.FloppyCredentials
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What survives a restart: the opaque context, one cursor per feed, and the mirror they describe. */
@Serializable
internal data class FloppySyncCheckpoint(
    val baseUrl: String,
    val context: String? = null,
    val generation: String? = null,
    val progressFeed: String? = null,
    val watchedFeed: String? = null,
    val progressCursor: Long = 0,
    val watchedCursor: Long = 0,
    val mirror: FloppyMirror = FloppyMirror(),
    val checkedAtEpochMs: Long = 0
) {
    val isCaughtUpOnce: Boolean get() = context != null
}

internal interface FloppyProgressStorage {
    suspend fun load(profileId: Int): String?
    suspend fun save(profileId: Int, payload: String)
    suspend fun remove(profileId: Int)
}

enum class FloppySyncError { UNAVAILABLE, INITIALIZING, REJECTED }

internal data class FloppyProgressState(
    val profileId: Int? = null,
    val baseUrl: String? = null,
    val projection: FloppyProgressProjection = FloppyProgressProjection.Empty,
    val hasLoaded: Boolean = false,
    val error: FloppySyncError? = null,
    val attemptedAtEpochMs: Long? = null
)

/**
 * Mirrors Floppy's progress and watched state following the reliable-sync (`contract=2`) workflow in
 * the Floppy client guide: bootstrap, stage both snapshots, reconcile (dropping what the baseline no
 * longer holds), then replay each feed from its bootstrap cursor, saving a cursor only after its page
 * is fully applied. Expired or invalid cursors and contexts trigger a fresh bootstrap.
 *
 * This class only reads. It never writes watched or progress state to Floppy from a feed row, so
 * echoes of this device's own writes cannot loop; they are applied as the absolute state they are.
 */
internal class FloppyProgressSyncRepository(
    private val storage: FloppyProgressStorage,
    private val session: FloppyProgressSession,
    private val remote: FloppySyncRemote,
    private val coroutineScope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val gate = TrackingRefreshGate()
    private var checkpoint: FloppySyncCheckpoint? = null
    private var lastConnection: FloppyConnection? = null

    private val mutableState = MutableStateFlow(FloppyProgressState())
    internal val state: StateFlow<FloppyProgressState> = mutableState.asStateFlow()

    init {
        coroutineScope.launch {
            session.connection.distinctUntilChanged().collectLatest { connection ->
                mutex.withLock {
                    val previous = lastConnection
                    if (previous != connection) {
                        checkpoint = null
                        mutableState.value = FloppyProgressState()
                    }
                    // Disconnecting removes only this profile's mirror. Nothing is deleted on the
                    // Floppy server and no other provider's data is touched.
                    if (previous?.isConnected == true && !connection.isConnected && previous.profileId == connection.profileId) {
                        runCatching { storage.remove(previous.profileId) }
                    }
                    lastConnection = connection
                }
                if (connection.isConnected) runCatching { ensureLoaded() }
            }
        }
    }

    internal fun currentProjection(): FloppyProgressProjection = mutableState.value.projection

    suspend fun ensureLoaded() = withContext(dispatcher) { mutex.withLock { loadCheckpoint() } }

    fun refreshAsync(intent: TrackingRefreshIntent) {
        coroutineScope.launch { refresh(intent) }
    }

    suspend fun refresh(intent: TrackingRefreshIntent) = withContext(dispatcher) {
        val connection = connected() ?: return@withContext
        gate.runIfNeeded(connection.profileId.toLong(), shouldRun = { shouldRefresh(intent, connection) }) {
            mutex.withLock { synchronize(connection, intent) }
        }
    }

    /** Local-only: forget one resume position (used with a best-effort Floppy clear by the caller). */
    suspend fun forgetProgress(contentId: String, season: Int?, episode: Int?) = withContext(dispatcher) {
        mutex.withLock {
            val current = checkpoint ?: return@withLock
            val mirror = current.mirror.removeProgress(contentId, season, episode)
            if (mirror !== current.mirror) publish(current.copy(mirror = mirror), persist = true)
        }
    }

    suspend fun clearRemoteProgress(contentId: String, season: Int?, episode: Int?) {
        val credentials = session.credentials() ?: return
        val body = floppyClearProgressBody(contentId, season, episode) ?: return
        try {
            remote.clearProgress(credentials, body)
        } catch (error: FloppySyncException) {
            if (error.status != 404) throw error
        }
    }

    private suspend fun synchronize(connection: FloppyConnection, intent: TrackingRefreshIntent) {
        val attemptedAt = now()
        val credentials = session.credentials()
        if (credentials == null || !stillCurrent(connection)) return
        try {
            val loaded = loadCheckpoint()
            val result = if (loaded?.isCaughtUpOnce == true) {
                try {
                    catchUp(credentials, loaded)
                } catch (error: FloppySyncException) {
                    if (!error.requiresBootstrap) throw error
                    bootstrap(credentials, connection)
                }
            } else {
                bootstrap(credentials, connection)
            }
            if (!stillCurrent(connection)) return
            publish(result.copy(checkedAtEpochMs = now()), persist = true)
            mutableState.value = mutableState.value.copy(error = null, attemptedAtEpochMs = attemptedAt)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!stillCurrent(connection)) return
            mutableState.value = mutableState.value.copy(
                error = when {
                    error is FloppySyncException && error.isInitializing -> FloppySyncError.INITIALIZING
                    error is FloppySyncException && (error.status == 401 || error.status == 403) -> FloppySyncError.REJECTED
                    else -> FloppySyncError.UNAVAILABLE
                },
                attemptedAtEpochMs = attemptedAt
            )
        }
    }

    private suspend fun bootstrap(credentials: FloppyCredentials, connection: FloppyConnection): FloppySyncCheckpoint {
        val boot = remote.bootstrap(credentials)
        require(boot.contract == 2) { "Unsupported Floppy sync contract ${boot.contract}" }
        val progressRows = readSnapshot(credentials, requireNotNull(boot.snapshots["progress"]) { "no progress snapshot" })
        val watchedRows = readSnapshot(credentials, requireNotNull(boot.snapshots["watched"]) { "no watched snapshot" })
        val stamp = now()
        // Floppy sends no timestamp on progress rows; order the baseline by sequence so the most
        // recently changed position leads Continue Watching.
        var mirror = FloppyMirror()
        progressRows.sortedByDescending { it.sequence ?: Long.MIN_VALUE }.forEachIndexed { index, row ->
            mirror = mirror.applyProgress(row, stamp - index)
        }
        watchedRows.forEach { mirror = mirror.applyWatched(it) }
        val base = FloppySyncCheckpoint(
            baseUrl = requireNotNull(connection.baseUrl),
            context = boot.context,
            generation = boot.generation,
            progressFeed = requireNotNull(boot.feeds["progress"]) { "no progress feed" },
            watchedFeed = requireNotNull(boot.feeds["watched"]) { "no watched feed" },
            progressCursor = boot.cursors["progress"] ?: 0,
            watchedCursor = boot.cursors["watched"] ?: 0,
            mirror = mirror
        )
        // The mirror is only published once the replay has caught up with the baseline.
        return catchUp(credentials, base)
    }

    private suspend fun readSnapshot(credentials: FloppyCredentials, url: String): List<FloppySyncRow> {
        val rows = mutableListOf<FloppySyncRow>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val page = remote.page(credentials, url, after = after)
            rows += page.results
            if (!page.hasMore || page.after == null) return rows
            after = page.after
        }
        throw IOException("Floppy snapshot exceeded $MAX_PAGES pages")
    }

    /** Replays both feeds from their saved cursors; each page is applied fully before its cursor is saved. */
    private suspend fun catchUp(credentials: FloppyCredentials, start: FloppySyncCheckpoint): FloppySyncCheckpoint {
        var current = start
        var pages = 0
        do {
            check(pages++ < MAX_PAGES) { "Floppy progress feed exceeded $MAX_PAGES pages" }
            val page = remote.page(credentials, requireNotNull(current.progressFeed), cursor = current.progressCursor)
            val stamp = now()
            var mirror = current.mirror
            page.results.forEach { mirror = mirror.applyProgress(it, stamp) }
            current = current.copy(mirror = mirror, progressCursor = page.nextCursor ?: current.progressCursor)
            saveCheckpoint(current)
        } while (page.hasMore)
        pages = 0
        do {
            check(pages++ < MAX_PAGES) { "Floppy watched feed exceeded $MAX_PAGES pages" }
            val page = remote.page(credentials, requireNotNull(current.watchedFeed), cursor = current.watchedCursor)
            var mirror = current.mirror
            page.results.forEach { mirror = mirror.applyWatched(it) }
            current = current.copy(mirror = mirror, watchedCursor = page.nextCursor ?: current.watchedCursor)
            saveCheckpoint(current)
        } while (page.hasMore)
        return current
    }

    private suspend fun saveCheckpoint(checkpoint: FloppySyncCheckpoint) {
        val connection = connected() ?: throw CancellationException("Floppy disconnected")
        if (connection.baseUrl != checkpoint.baseUrl) throw CancellationException("Floppy account changed")
        storage.save(connection.profileId, json.encodeToString(checkpoint))
    }

    private suspend fun loadCheckpoint(): FloppySyncCheckpoint? {
        val connection = connected() ?: return null
        checkpoint?.takeIf { it.baseUrl == connection.baseUrl }?.let { return it }
        val saved = storage.load(connection.profileId)
            ?.let { runCatching { json.decodeFromString<FloppySyncCheckpoint>(it) }.getOrNull() }
            ?.takeIf { it.baseUrl == connection.baseUrl }
        if (!stillCurrent(connection)) return null
        if (saved != null) {
            checkpoint = saved
            mutableState.value = stateOf(connection, saved)
        }
        return saved
    }

    private suspend fun publish(next: FloppySyncCheckpoint, persist: Boolean) {
        val connection = connected() ?: return
        if (persist) saveCheckpoint(next)
        if (!stillCurrent(connection)) return
        checkpoint = next
        mutableState.value = stateOf(connection, next).copy(
            error = mutableState.value.error, attemptedAtEpochMs = mutableState.value.attemptedAtEpochMs
        )
    }

    private fun stateOf(connection: FloppyConnection, saved: FloppySyncCheckpoint) = FloppyProgressState(
        profileId = connection.profileId,
        baseUrl = connection.baseUrl,
        projection = FloppyProgressProjection(saved.mirror),
        hasLoaded = saved.isCaughtUpOnce
    )

    private fun connected(): FloppyConnection? = session.currentConnection().takeIf { it.isConnected }

    private fun stillCurrent(connection: FloppyConnection) = session.currentConnection() == connection

    private fun shouldRefresh(intent: TrackingRefreshIntent, connection: FloppyConnection): Boolean {
        if (!stillCurrent(connection)) return false
        if (intent != TrackingRefreshIntent.AUTOMATIC) return true
        val current = mutableState.value
        val last = maxOf(current.attemptedAtEpochMs ?: 0L, checkpoint?.checkedAtEpochMs ?: 0L)
        val interval = if (current.error != null) ERROR_RETRY_MS else AUTOMATIC_INTERVAL_MS
        return now() - last !in 0 until interval
    }

    companion object {
        const val AUTOMATIC_INTERVAL_MS = 2L * 60 * 1_000
        const val ERROR_RETRY_MS = 60_000L
        private const val MAX_PAGES = 400
    }
}
