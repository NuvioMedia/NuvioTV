package com.nuvio.tv.core.sync.androidtv

import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "LauncherCatalogChannels"

/**
 * Publishes the active profile's selected addon catalogs as Android TV launcher channels.
 *
 * Catalogs are fetched through [CatalogRepository], so a selected catalog is published even if
 * its Home row was never scrolled into view. Channels refresh when the profile, the installed
 * addons, or the selection changes, and every [REFRESH_INTERVAL_MS] while the app runs. A failed
 * fetch keeps the channel's previous titles.
 */
@Singleton
class LauncherCatalogChannelSyncService @Inject constructor(
    private val publisher: LauncherCatalogChannelPublisher,
    private val store: LauncherCatalogChannelStore,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val profileManager: ProfileManager
) {
    private data class Request(
        val profileId: Int,
        val choices: List<LauncherCatalogChoice>,
        val selected: Set<String>,
        val tick: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val lastTiles = mutableMapOf<String, List<LauncherCatalogTile>>()
    private val fetchedAtTick = mutableMapOf<String, Long>()
    private var lastProfileId: Int? = null

    /** Catalogs the active profile can publish, for the settings screen. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val choices: Flow<List<LauncherCatalogChoice>> = profileManager.activeProfileId
        .flatMapLatest { addonRepository.getInstalledAddons() }
        .map(LauncherCatalogChannels::choices)
        .distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val selectedCatalogKeys: Flow<Set<String>> = profileManager.activeProfileId
        .flatMapLatest(store::selectedCatalogKeys)

    suspend fun setSelected(catalogKey: String, selected: Boolean) {
        store.setSelected(profileManager.activeProfileId.value, catalogKey, selected)
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start() {
        if (!publisher.isSupported()) return
        scope.launch {
            // Leave startup bandwidth to Home; channels from the last run stay visible meanwhile.
            delay(STARTUP_DELAY_MS)
            profileManager.activeProfileId
                .flatMapLatest { profileId ->
                    combine(
                        addonRepository.getInstalledAddons().map(LauncherCatalogChannels::choices),
                        store.selectedCatalogKeys(profileId),
                        refreshTicks()
                    ) { choices, selected, tick -> Request(profileId, choices, selected, tick) }
                }
                .debounce(DEBOUNCE_MS)
                .collect { request ->
                    runCatching { publish(request) }
                        .onFailure { if (it is CancellationException) throw it else Log.w(TAG, "publish failed", it) }
                }
        }
    }

    private suspend fun publish(request: Request) = lock.withLock {
        if (lastProfileId != request.profileId) {
            lastTiles.clear()
            fetchedAtTick.clear()
            lastProfileId = request.profileId
        }
        val selected = request.choices.filter { it.key in request.selected }
        val selectedKeys = selected.map { it.key }.toSet()
        lastTiles.keys.retainAll(selectedKeys)
        fetchedAtTick.keys.retainAll(selectedKeys)
        // Withdraw deselected channels before fetching the rest.
        publisher.reconcile(selected.mapNotNull { choice -> lastTiles[choice.key]?.let { channel(choice, it) } })

        // Only newly selected catalogs, and every catalog once per refresh tick, are fetched.
        for (choice in selected) {
            if (profileManager.activeProfileId.value != request.profileId) return@withLock
            if (fetchedAtTick[choice.key] == request.tick && choice.key in lastTiles) continue
            val tiles = fetch(choice) ?: continue
            lastTiles[choice.key] = tiles
            fetchedAtTick[choice.key] = request.tick
        }
        val channels = selected.mapNotNull { choice -> lastTiles[choice.key]?.let { channel(choice, it) } }
        publisher.reconcile(channels)
        Log.d(TAG, "Published ${channels.size} catalog channels for profile ${request.profileId}")
    }

    private suspend fun fetch(choice: LauncherCatalogChoice): List<LauncherCatalogTile>? = try {
        withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            catalogRepository.getCatalog(
                addonBaseUrl = choice.addon.baseUrl,
                addonId = choice.addon.id,
                addonName = choice.addon.displayName,
                catalogId = choice.catalog.id,
                catalogName = choice.catalog.name,
                type = choice.catalog.apiType,
                skip = 0,
                skipStep = LauncherCatalogChannels.MAX_TILES,
                extraArgs = choice.extraArgs,
                supportsSkip = false,
                posterScreen = CustomPosterScreen.TV_RECOMMENDATIONS
            ).filterIsInstance<NetworkResult.Success<com.nuvio.tv.domain.model.CatalogRow>>()
                .first()
                .let { LauncherCatalogChannels.tiles(it.data.items) }
        }.also { if (it == null) Log.w(TAG, "Catalog fetch timed out") }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "Catalog fetch failed", error)
        null
    }

    private fun channel(choice: LauncherCatalogChoice, tiles: List<LauncherCatalogTile>) =
        LauncherCatalogChannel(choice.key, choice.channelTitle, tiles)

    private fun refreshTicks(): Flow<Long> = flow {
        var tick = 0L
        while (true) {
            emit(tick++)
            delay(REFRESH_INTERVAL_MS)
        }
    }

    private companion object {
        const val DEBOUNCE_MS = 1_500L
        const val STARTUP_DELAY_MS = 10_000L
        const val FETCH_TIMEOUT_MS = 30_000L
        const val REFRESH_INTERVAL_MS = 30 * 60_000L
    }
}
