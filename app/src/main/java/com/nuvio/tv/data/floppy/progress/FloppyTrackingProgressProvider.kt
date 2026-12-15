package com.nuvio.tv.data.floppy.progress

import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.parseTrackingExternalIds
import com.nuvio.tv.data.floppy.floppyCompletionThresholdPercent
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Watch Progress and Continue Watching backed by Floppy's reliable-sync feeds. Read-only. */
@Singleton
class FloppyTrackingProgressProvider internal constructor(
    private val sync: FloppyProgressSyncRepository,
    session: FloppyProgressSession,
    layout: LayoutPreferenceDataStore,
    private val settingsDataStore: TraktSettingsDataStore? = null
) : TrackingProgressProvider {
    @Inject
    constructor(
        sync: FloppyProgressSyncRepositoryHolder,
        session: FloppyProgressSession,
        layout: LayoutPreferenceDataStore,
        settingsDataStore: TraktSettingsDataStore
    ) : this(sync.repository, session, layout, settingsDataStore)

    override val providerId = TrackingProviderId.FLOPPY
    override val isAuthenticated: Flow<Boolean> = session.connection.map { it.isConnected }.distinctUntilChanged()

    /** The bar Floppy's stop is sent with, so a pause on the server stays resumable here too. */
    override suspend fun completionThresholdPercent(contentEndPercent: Double?): Double? =
        settingsDataStore?.let { store ->
            floppyCompletionThresholdPercent(
                userThresholdPercent = store.floppyWatchedThresholdPercent.first(),
                contentEndPercent = contentEndPercent
            )
        }

    private val projection = sync.state.map { it.projection }.distinctUntilChanged()

    override val allProgress = projection.map { it.progress }.loadOnStart()
    override val watchedItems: Flow<List<WatchedItem>> = projection.map { it.watchedItems }.loadOnStart()
    override val watchedMovieIds = projection.map { it.watchedMovieIds }.loadOnStart()
    override val nextUpSeeds = combine(projection, layout.nextUpFromFurthestEpisode) { projection, furthest ->
        projection.nextUp(furthest)
    }.loadOnStart()
    override val remoteProgressLoaded = sync.state.map { it.hasLoaded }.distinctUntilChanged()

    override fun episodeProgress(contentId: String): Flow<Map<Pair<Int, Int>, WatchProgress>> =
        projection.map { it.episodeProgress(contentId) }.loadOnStart()

    override fun airedEpisodeOrder(contentId: String): Flow<List<Pair<Int, Int>>> = flowOf(emptyList())

    override fun isWatched(contentId: String, videoId: String?, season: Int?, episode: Int?): Flow<Boolean> =
        projection.map { it.isWatched(contentId, season, episode) }.loadOnStart()

    override suspend fun watchedShowEpisodes(): Map<String, Set<Pair<Int, Int>>> {
        sync.refresh(TrackingRefreshIntent.AUTOMATIC)
        return sync.currentProjection().watchedShowEpisodes
    }

    override suspend fun showIdSiblings(): Map<String, Set<String>> {
        sync.ensureLoaded()
        return sync.currentProjection().showIdSiblings
    }

    override fun isWatchedByVideoId(videoId: String, episode: Int): Boolean? {
        val parts = videoId.split(':')
        if (parts.size < 3 || parts.last().toIntOrNull() != episode) return null
        val season = parts[parts.lastIndex - 1].toIntOrNull() ?: return null
        val parent = parts.dropLast(2).joinToString(":")
        if (retainsLocalProgress(parent)) return null
        return sync.currentProjection().isWatched(parent, season, episode)
    }

    override suspend fun refresh(intent: TrackingRefreshIntent) = sync.refresh(intent)

    /** Forgets the position here, then asks Floppy to clear it. A failed remote clear is not fatal. */
    override suspend fun removeProgress(contentId: String, season: Int?, episode: Int?) {
        sync.forgetProgress(contentId, season, episode)
        runCatching { sync.clearRemoteProgress(contentId, season, episode) }
    }

    override fun applyOptimisticProgress(progress: WatchProgress, quiet: Boolean) = Unit
    override fun applyOptimisticRemoval(contentId: String, season: Int?, episode: Int?) = Unit
    override fun clearOptimistic() = Unit
    override fun isHiddenFromProgress(contentId: String): Boolean = false
    override suspend fun prepareNextUpSeed(progress: WatchProgress): WatchProgress = progress

    /** A title Floppy cannot identify (anything but IMDb or TMDB) keeps its local progress. */
    override fun retainsLocalProgress(contentId: String): Boolean = !contentId.hasFloppyIdentity()
    override fun retainsLocalWatchedEpisode(item: WatchedItem): Boolean = retainsLocalProgress(item.contentId)

    private fun String.hasFloppyIdentity(): Boolean = parseTrackingExternalIds(this).let { ids ->
        ids.imdb != null || ids.tmdb != null
    }

    private fun <T> Flow<T>.loadOnStart(): Flow<T> = onStart {
        sync.ensureLoaded()
        sync.refreshAsync(TrackingRefreshIntent.AUTOMATIC)
    }.distinctUntilChanged()
}
