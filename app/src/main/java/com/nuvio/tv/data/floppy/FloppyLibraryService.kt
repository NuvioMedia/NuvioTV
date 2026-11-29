package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingRefreshGate
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

const val FLOPPY_LIBRARY_PLANNING_KEY = "floppy:planning"

/** Floppy's saved titles are read-only here: the client guide documents no write for them. */
class FloppyLibraryReadOnlyException : UnsupportedOperationException(
    "Floppy saved titles can only be read in NuvioTV. Add or remove them in Floppy."
)

/** Floppy refused the saved credentials (revoked, expired, or missing the watchlist:read permission). */
class FloppyLibraryAuthException(cause: Throwable) : java.io.IOException(
    "Floppy refused this connection. Reconnect Floppy in Settings, Trackers.",
    cause
)

/**
 * The Floppy library source: saved titles for the active profile's connection, held in memory.
 *
 * Nothing is merged into the local library or another tracker's data; the list is replaced by every
 * full read. Data only shows while it belongs to the profile's current connection, so a profile
 * switch, reconnect to another server or account, or disconnect never shows another account's titles.
 */
@Singleton
class FloppyLibraryService internal constructor(
    private val remote: FloppySavedTitlesRemote,
    private val account: FloppyLibraryAccount,
    private val scope: CoroutineScope,
    private val now: () -> Long
) {
    @Inject
    constructor(remote: FloppySavedTitlesRemote, account: FloppyLibraryAccount) : this(
        remote,
        account,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        System::currentTimeMillis
    )

    private data class Loaded(
        val connection: FloppyLibraryConnection,
        val snapshot: FloppySavedTitlesSnapshot,
        val loadedAt: Long
    )

    private data class Failure(val connection: FloppyLibraryConnection, val error: Exception, val at: Long)

    private val refreshGate = TrackingRefreshGate()
    private val loaded = MutableStateFlow<Loaded?>(null)
    private val refreshingFor = MutableStateFlow<FloppyLibraryConnection?>(null)
    private val failure = MutableStateFlow<Failure?>(null)

    init {
        // Disconnecting or switching account drops the data at once instead of waiting for a refresh.
        scope.launch {
            account.connection.collect { connection ->
                if (loaded.value?.connection != connection) loaded.value = null
                if (failure.value?.connection != connection) failure.value = null
            }
        }
    }

    private val visible = combine(loaded, account.connection) { data, connection ->
        data?.takeIf { connection != null && it.connection == connection }
    }.distinctUntilChanged()

    val isAuthenticated: Flow<Boolean> = account.connection.map { it != null }.distinctUntilChanged()

    val isRefreshing: Flow<Boolean> = combine(refreshingFor, account.connection) { refreshing, connection ->
        refreshing != null && refreshing == connection
    }.distinctUntilChanged()

    val items: Flow<List<LibraryEntry>> = visible
        .map { data -> data?.snapshot?.titles.orEmpty().map(FloppySavedTitle::toLibraryEntry) }
        .onStart { refreshAsync() }
        .distinctUntilChanged()

    val tabs: Flow<List<LibraryListTab>> = account.connection
        .map { connection -> if (connection != null) listOf(FLOPPY_PLANNING_TAB) else emptyList() }
        .distinctUntilChanged()

    /** Saved titles of the latest read that could not be placed. They are never matched by title. */
    val skippedTitles: Flow<List<FloppySkippedTitle>> = visible
        .map { it?.snapshot?.skipped.orEmpty() }
        .distinctUntilChanged()

    fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> = visible
        .map { data -> membershipOf(data?.snapshot, itemId, itemType, null, null) }
        .onStart { refreshAsync() }
        .distinctUntilChanged()

    suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        refresh(TrackingRefreshIntent.AUTOMATIC)
        val data = visibleNow()
            ?: throw failure.value?.error ?: IllegalStateException("Floppy saved titles are not loaded")
        val member = membershipOf(data.snapshot, item.itemId, item.itemType, item.imdbId, item.tmdbId?.toLong())
        return ListMembershipSnapshot(mapOf(FLOPPY_LIBRARY_PLANNING_KEY to member.isNotEmpty()))
    }

    /** Saved titles have no documented write, so a change that would alter membership is refused. */
    suspend fun applyMembershipChanges(item: LibraryEntryInput, changes: ListMembershipChanges) {
        val desired = changes.desiredMembership[FLOPPY_LIBRARY_PLANNING_KEY] ?: return
        val current = getMembershipSnapshot(item).listMembership[FLOPPY_LIBRARY_PLANNING_KEY] == true
        if (desired != current) throw FloppyLibraryReadOnlyException()
    }

    suspend fun refresh(intent: TrackingRefreshIntent) {
        val connection = account.current() ?: return
        refreshGate.runIfNeeded(connection.hashCode().toLong(), { shouldRefresh(connection, intent) }) {
            if (!shouldRefresh(connection, intent)) return@runIfNeeded
            refreshingFor.value = connection
            try {
                val snapshot = remote.readAll(connection.credentials)
                // A profile switch or reconnect while reading means these titles belong to nobody now.
                if (account.current() == connection) {
                    loaded.value = Loaded(connection, snapshot, now())
                    failure.value = null
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (account.current() == connection) {
                    failure.value = Failure(connection, error.asLibraryError(), now())
                }
            } finally {
                refreshingFor.value = null
            }
        }
        if (intent != TrackingRefreshIntent.AUTOMATIC) {
            failure.value?.takeIf { it.connection == connection }?.let { throw it.error }
        }
    }

    private fun shouldRefresh(connection: FloppyLibraryConnection, intent: TrackingRefreshIntent): Boolean {
        if (account.current() != connection) return false
        if (intent != TrackingRefreshIntent.AUTOMATIC) return true
        val time = now()
        failure.value?.takeIf { it.connection == connection }?.let { failed ->
            if (time - failed.at in 0 until ERROR_RETRY_MS) return false
        }
        val data = loaded.value?.takeIf { it.connection == connection } ?: return true
        return time - data.loadedAt !in 0 until AUTOMATIC_INTERVAL_MS
    }

    private fun visibleNow(): Loaded? {
        val connection = account.current() ?: return null
        return loaded.value?.takeIf { it.connection == connection }
    }

    private fun refreshAsync() {
        scope.launch {
            try {
                refresh(TrackingRefreshIntent.AUTOMATIC)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Automatic refresh records its failure and retries later; nothing to report here.
            }
        }
    }

    private fun Exception.asLibraryError(): Exception =
        if (this is FloppyApiException && (status == 401 || status == 403)) FloppyLibraryAuthException(this) else this

    companion object {
        const val AUTOMATIC_INTERVAL_MS = 5L * 60L * 1000L
        const val ERROR_RETRY_MS = 60L * 1000L
    }
}

internal val FLOPPY_PLANNING_TAB = LibraryListTab(
    key = FLOPPY_LIBRARY_PLANNING_KEY,
    title = "Planning",
    type = LibraryListTab.Type.WATCHLIST,
    trackingProviderId = "floppy",
    supportedContentTypes = setOf("movie", "series"),
    // Saved titles are read-only, so Floppy is never offered as somewhere to add a title.
    isMembershipDestination = false
)

internal fun FloppySavedTitle.toLibraryEntry(): LibraryEntry = LibraryEntry(
    id = contentId,
    type = kind.libraryType,
    name = title,
    poster = posterUrl,
    background = null,
    logo = null,
    description = description,
    releaseInfo = year?.toString(),
    imdbRating = null,
    genres = genres,
    addonBaseUrl = null,
    listKeys = setOf(FLOPPY_LIBRARY_PLANNING_KEY),
    listedAt = savedAtEpochMs,
    imdbId = imdbId,
    tmdbId = tmdbId.takeIf { it <= Int.MAX_VALUE }?.toInt(),
    rawPosterUrl = posterUrl,
    trackingProviderId = "floppy",
    trackingProviderItemId = "floppy:${kind.wireValue}:$tmdbId"
)

private fun normalizedKind(itemType: String): FloppySavedTitle.Kind? = when (itemType.trim().lowercase()) {
    "movie" -> FloppySavedTitle.Kind.MOVIE
    "series", "tv", "show", "anime" -> FloppySavedTitle.Kind.SERIES
    else -> null
}

/** Matches by id and type only (IMDb, or TMDB as `tmdb:N`), never by title. */
private fun membershipOf(
    snapshot: FloppySavedTitlesSnapshot?,
    itemId: String,
    itemType: String,
    imdbId: String?,
    tmdbId: Long?
): Set<String> {
    val kind = normalizedKind(itemType) ?: return emptySet()
    val id = itemId.trim()
    val tmdb = tmdbId ?: Regex("""tmdb:(?:movie:|tv:)?([0-9]+)""").matchEntire(id)?.groupValues?.get(1)?.toLongOrNull()
    val imdb = imdbId ?: id.takeIf { Regex("tt[0-9]+").matches(it) }
    val member = snapshot?.titles.orEmpty().any { title ->
        title.kind == kind && (
            (imdb != null && title.imdbId == imdb) || (tmdb != null && title.tmdbId == tmdb)
            )
    }
    return if (member) setOf(FLOPPY_LIBRARY_PLANNING_KEY) else emptySet()
}
