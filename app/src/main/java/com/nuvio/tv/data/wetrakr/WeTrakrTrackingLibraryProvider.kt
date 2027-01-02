package com.nuvio.tv.data.wetrakr

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tracking.LibraryMembershipLookup
import com.nuvio.tv.core.tracking.TrackingLibraryProvider
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

internal const val WETRAKR_WATCHLIST_KEY = "wetrakr:watchlist"
internal const val WETRAKR_NEXT_EPISODES_KEY = "wetrakr:next"
internal const val WETRAKR_STATUS_SELECTION_GROUP = "wetrakr:status"

internal data class WeTrakrLibrarySection(
    val key: String,
    val title: String,
    val apiStatus: String,
    val status: WeTrakrListStatus?,
    val supportedContentTypes: Set<String>,
    val isMembershipDestination: Boolean,
    val type: LibraryListTab.Type = LibraryListTab.Type.STATUS
)

internal val weTrakrLibrarySections = listOf(
    WeTrakrLibrarySection(
        WETRAKR_NEXT_EPISODES_KEY, "Next Episodes", "", null, setOf("series"), isMembershipDestination = false
    ),
    WeTrakrLibrarySection(
        "wetrakr:status:watching", "Watching", "watching", WeTrakrListStatus.WATCHING, setOf("series"), true
    ),
    WeTrakrLibrarySection(
        "wetrakr:status:waiting", "Waiting", "waiting", WeTrakrListStatus.WAITING, setOf("series"), false
    ),
    WeTrakrLibrarySection(
        WETRAKR_WATCHLIST_KEY, "Planning", "planning", null, setOf("movie", "series"), true,
        LibraryListTab.Type.WATCHLIST
    ),
    WeTrakrLibrarySection(
        "wetrakr:status:watched", "Watched", "watched", WeTrakrListStatus.WATCHED, setOf("movie", "series"), false
    ),
    WeTrakrLibrarySection(
        "wetrakr:status:hold", "On Hold", "hold", WeTrakrListStatus.HOLD, setOf("series"), true
    ),
    WeTrakrLibrarySection(
        "wetrakr:status:dropped", "Dropped", "dropped", WeTrakrListStatus.DROPPED, setOf("movie", "series"), true
    )
)

internal fun weTrakrLibrarySection(key: String): WeTrakrLibrarySection? =
    weTrakrLibrarySections.firstOrNull { it.key == key }

private fun weTrakrSection(status: WeTrakrListStatus): WeTrakrLibrarySection =
    weTrakrLibrarySections.first { it.status == status }

@Singleton
class WeTrakrTrackingLibraryProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: WeTrakrApiClient,
    private val sync: WeTrakrSyncRepository,
    auth: WeTrakrAuthStore,
    profiles: ProfileManager,
    tracking: WeTrakrTrackingProvider
) : TrackingLibraryProvider {
    override val providerId = TrackingProviderId.WETRAKR
    override val isAuthenticated = tracking.isAuthenticated
    private val snapshot: Flow<WeTrakrSyncSnapshot?> =
        combine(sync.state, auth.state, profiles.activeProfileId) { state, authorization, profileId ->
            state.snapshot?.takeIf {
                authorization.isAuthenticated && state.scope == authorization.scope &&
                    authorization.scope.profileId == profileId && it.isInitialized
            }
        }.distinctUntilChanged()
    override val isRefreshing = sync.state.map { it.isLoading }.distinctUntilChanged()
    override val items = snapshot.map { current ->
        current?.let { weTrakrLibraryEntries(it.watchlist, it.statuses) }.orEmpty()
    }.loadOnStart()
    override val tabs = snapshot.map { current -> if (current == null) emptyList() else SECTION_TABS }.loadOnStart()

    override fun recognizesListKey(key: String): Boolean = weTrakrLibrarySection(key) != null

    override fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> = snapshot.map { current ->
        val type = weTrakrLibraryType(itemType)
        current?.let { weTrakrMembershipKeys(it, type) { ids -> itemId in ids.aliases() } }.orEmpty()
    }.distinctUntilChanged()

    override fun observeMembershipLookup(): Flow<LibraryMembershipLookup> =
        snapshot.map { current -> weTrakrMembershipLookup(current) }.loadOnStart()

    override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean> {
        check(!weTrakrHasWatchHistoryStatus(currentMembership)) { context.getString(R.string.wetrakr_library_already_watched) }
        return currentMembership.mapValues { false }.toMutableMap().apply {
            if (currentMembership.none { (key, selected) -> selected && weTrakrLibrarySection(key)?.isMembershipDestination == true }) {
                this[WETRAKR_WATCHLIST_KEY] = true
            }
        }
    }

    override suspend fun getMembershipSnapshot(item: LibraryEntryInput): ListMembershipSnapshot {
        sync.ensureLoaded()
        val target = item.weTrakrLibraryTarget()
        val current = sync.currentSnapshot()
        val keys = if (target == null || current == null) emptySet() else {
            weTrakrMembershipKeys(current, target.type) { ids -> ids.matches(target.media.ids) }
        }
        return ListMembershipSnapshot(weTrakrLibrarySections.associate { it.key to (it.key in keys) })
    }

    override suspend fun applyMembershipChanges(
        item: LibraryEntryInput,
        changes: ListMembershipChanges,
        destructiveRemovalConfirmed: Boolean
    ) {
        val desiredSections = weTrakrLibrarySections.filter {
            it.isMembershipDestination && changes.desiredMembership[it.key] == true
        }
        require(desiredSections.size <= 1) { "A WeTrakr title can have only one status" }
        val desired = desiredSections.singleOrNull()
        val target = requireNotNull(item.weTrakrLibraryTarget()) { "WeTrakr needs an IMDb, TMDB or TVDB id" }
        val contentType = if (target.type == WeTrakrItemType.MOVIE) "movie" else "series"
        require(desired == null || contentType in desired.supportedContentTypes) {
            "${desired?.title} does not support $contentType"
        }
        val scope = sync.currentScope()
        sync.write(scope, setOf(WeTrakrSyncBucket.WATCHLIST, WeTrakrSyncBucket.STATUSES)) { current ->
            val currentSection = weTrakrCurrentSection(current, target)
            if (currentSection == desired) return@write current to Unit
            val body = { status: String -> weTrakrTrackingBody(listOf(WeTrakrTrackingChange(target, null)), status) }
            when {
                desired != null -> api.post("/sync/tracking", body(desired.apiStatus), scope)
                currentSection?.isMembershipDestination == true -> api.post("/sync/tracking/remove", body(currentSection.apiStatus), scope)
                else -> return@write current to Unit
            }
            val watchlist = current.watchlist.filterNot { it.type == target.type && it.media.ids.matches(target.media.ids) }
            val statuses = current.statuses.filterNot { it.type == target.type && it.media.ids.matches(target.media.ids) }
            val next = current.copy(
                watchlist = if (desired?.key == WETRAKR_WATCHLIST_KEY) {
                    watchlist + WeTrakrWatchlistItem(target.type, target.media, Instant.now().toString())
                } else watchlist,
                statuses = desired?.status?.let { status ->
                    listOf(WeTrakrStatusItem(target.type, target.media, status, rank = -1)) + statuses
                } ?: statuses
            )
            next to Unit
        }
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = sync.refresh(intent)

    private fun <T> Flow<T>.loadOnStart(): Flow<T> = onStart {
        sync.ensureLoaded()
        sync.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }.distinctUntilChanged()

    private companion object {
        val SECTION_TABS = weTrakrLibrarySections.map { section ->
            LibraryListTab(
                key = section.key,
                title = section.title,
                type = section.type,
                trackingProviderId = WeTrakrProgressProjection.PROVIDER_ID,
                selectionGroup = WETRAKR_STATUS_SELECTION_GROUP.takeIf { section.key != WETRAKR_NEXT_EPISODES_KEY },
                supportedContentTypes = section.supportedContentTypes,
                isMembershipDestination = section.isMembershipDestination,
                status = section.sharedStatus
            )
        }
    }
}

internal val WeTrakrLibrarySection.sharedStatus: TrackingListStatus?
    get() = when {
        key == WETRAKR_WATCHLIST_KEY -> TrackingListStatus.PLAN_TO_WATCH
        status == WeTrakrListStatus.WATCHING -> TrackingListStatus.WATCHING
        status == WeTrakrListStatus.HOLD -> TrackingListStatus.ON_HOLD
        status == WeTrakrListStatus.DROPPED -> TrackingListStatus.DROPPED
        else -> null
    }

internal fun weTrakrHasWatchHistoryStatus(membership: Map<String, Boolean>): Boolean =
    membership[weTrakrSection(WeTrakrListStatus.WATCHED).key] == true ||
        membership[weTrakrSection(WeTrakrListStatus.WAITING).key] == true

internal fun weTrakrMembershipLookup(snapshot: WeTrakrSyncSnapshot?): LibraryMembershipLookup {
    val saved = HashSet<Pair<WeTrakrItemType, String>>()
    snapshot?.watchlist?.forEach { item -> item.media.ids.aliases().forEach { saved += item.type to it } }
    snapshot?.statuses?.filter { it.status != WeTrakrListStatus.DROPPED }
        ?.forEach { item -> item.media.ids.aliases().forEach { saved += item.type to it } }
    return LibraryMembershipLookup { itemId, itemType -> (weTrakrLibraryType(itemType) to itemId) in saved }
}

internal fun weTrakrMembershipKeys(
    snapshot: WeTrakrSyncSnapshot,
    type: WeTrakrItemType,
    matches: (WeTrakrIds) -> Boolean
): Set<String> = buildSet {
    if (snapshot.watchlist.any { it.type == type && matches(it.media.ids) }) add(WETRAKR_WATCHLIST_KEY)
    snapshot.statuses.filter { it.type == type && matches(it.media.ids) }.forEach { item ->
        add(weTrakrSection(item.status).key)
        if (item.status == WeTrakrListStatus.WATCHING && item.nextEpisode != null) add(WETRAKR_NEXT_EPISODES_KEY)
    }
}

internal fun weTrakrCurrentSection(snapshot: WeTrakrSyncSnapshot, target: WeTrakrTarget): WeTrakrLibrarySection? {
    if (snapshot.watchlist.any { it.type == target.type && it.media.ids.matches(target.media.ids) }) {
        return weTrakrLibrarySection(WETRAKR_WATCHLIST_KEY)
    }
    return snapshot.statuses.firstOrNull { it.type == target.type && it.media.ids.matches(target.media.ids) }
        ?.let { weTrakrSection(it.status) }
}

internal fun weTrakrLibraryType(itemType: String): WeTrakrItemType =
    if (itemType.trim().lowercase() in setOf("movie", "film")) WeTrakrItemType.MOVIE else WeTrakrItemType.SHOW

internal fun LibraryEntryInput.weTrakrLibraryTarget(): WeTrakrTarget? {
    val fromItemId = when {
        itemId.startsWith("tt") -> WeTrakrIds(imdb = itemId.substringBefore(':'))
        itemId.startsWith("imdb:") -> WeTrakrIds(imdb = itemId.removePrefix("imdb:").substringBefore(':'))
        itemId.startsWith("tmdb:") -> WeTrakrIds(tmdb = itemId.removePrefix("tmdb:").substringBefore(':').toLongOrNull())
        itemId.startsWith("tvdb:") -> WeTrakrIds(tvdb = itemId.removePrefix("tvdb:").substringBefore(':').toLongOrNull())
        else -> WeTrakrIds()
    }
    val ids = WeTrakrIds(
        imdb = (imdbId ?: fromItemId.imdb)?.takeIf { it.matches(Regex("tt[0-9]+")) },
        tmdb = (tmdbId?.toLong() ?: fromItemId.tmdb)?.takeIf { it > 0L },
        tvdb = fromItemId.tvdb?.takeIf { it > 0L }
    ).takeUnless { it.isEmpty } ?: return null
    return WeTrakrTarget(
        weTrakrLibraryType(itemType),
        WeTrakrMedia(ids, title = title, year = year, poster = poster, backdrop = background, genres = genres)
    )
}

internal fun weTrakrLibraryEntries(
    watchlist: List<WeTrakrWatchlistItem>,
    statuses: List<WeTrakrStatusItem> = emptyList()
): List<LibraryEntry> {
    val planned = watchlist
        .sortedByDescending { item -> item.addedAt?.let { runCatching { weTrakrTimestamp(it) }.getOrNull() } ?: 0L }
        .mapIndexedNotNull { index, item ->
            weTrakrLibraryEntry(
                item.type, item.media, WETRAKR_WATCHLIST_KEY, index,
                item.addedAt?.let { runCatching { weTrakrTimestamp(it) }.getOrNull() } ?: 0L
            )
        }
    val listed = statuses.groupBy { it.status }.flatMap { (status, items) ->
        items.sortedBy { it.rank }.flatMapIndexed { index, item ->
            listOfNotNull(
                weTrakrLibraryEntry(item.type, item.media, weTrakrSection(status).key, index, 0L),
                item.takeIf { status == WeTrakrListStatus.WATCHING && it.nextEpisode != null }?.let {
                    weTrakrLibraryEntry(it.type, it.media, WETRAKR_NEXT_EPISODES_KEY, index, 0L, it.nextEpisodeLabel())
                }
            )
        }
    }
    return (planned + listed)
        .groupBy { "${it.type}:${it.id}" }
        .map { (_, entries) ->
            entries.reduce { merged, entry ->
                merged.copy(
                    listKeys = merged.listKeys + entry.listKeys,
                    listRanks = merged.listRanks + entry.listRanks,
                    listedAt = maxOf(merged.listedAt, entry.listedAt),
                    description = merged.description ?: entry.description
                )
            }
        }
}

private fun WeTrakrStatusItem.nextEpisodeLabel(): String {
    val code = "S%02dE%02d".format(nextSeason, nextEpisode)
    return nextEpisodeTitle?.let { "$code \u2022 $it" } ?: code
}

private fun weTrakrLibraryEntry(
    type: WeTrakrItemType,
    media: WeTrakrMedia,
    key: String,
    rank: Int,
    listedAt: Long,
    description: String? = null
): LibraryEntry? {
    val contentId = media.ids.contentId ?: return null
    val isMovie = type == WeTrakrItemType.MOVIE
    return LibraryEntry(
        id = contentId,
        type = if (isMovie) "movie" else "series",
        name = media.title ?: contentId,
        poster = media.poster,
        background = media.backdrop,
        logo = null,
        description = description,
        releaseInfo = media.year?.toString(),
        imdbRating = null,
        genres = media.genres,
        addonBaseUrl = null,
        listKeys = setOf(key),
        listRanks = mapOf(key to rank),
        listedAt = listedAt,
        imdbId = media.ids.imdb,
        tmdbId = media.ids.tmdb?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
        trackingProviderId = WeTrakrProgressProjection.PROVIDER_ID,
        trackingProviderItemId = media.id?.toString(),
        rawPosterUrl = media.poster
    )
}
