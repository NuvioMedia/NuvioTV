package com.nuvio.tv.ui.screens.home

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

internal const val HOME_EAGER_CATALOG_COUNT = 4
private const val GRID_PREFETCH_CAP = 12
private const val PREFETCH_ADDONS_TIMEOUT_MS = 1_500L

internal fun selectEagerHomeCatalogs(
    addons: List<Addon>,
    disabledHomeCatalogKeys: Set<String>,
    heroCatalogKeys: Set<String>,
    homeLayout: HomeLayout,
    eagerCount: Int = HOME_EAGER_CATALOG_COUNT
): List<Pair<Addon, CatalogDescriptor>> {
    val catalogsToLoad = addons.flatMap { addon ->
        addon.catalogs
            .filterNot { catalog ->
                !catalog.shouldShowOnHome() || isHomeCatalogDisabled(
                    disabledHomeCatalogKeys = disabledHomeCatalogKeys,
                    addonBaseUrl = addon.baseUrl,
                    addonId = addon.id,
                    type = catalog.apiType,
                    catalogId = catalog.id,
                    catalogName = catalog.name
                )
            }
            .map { catalog -> addon to catalog }
    }

    val alreadyLoadingKeys = catalogsToLoad.map { (addon, catalog) ->
        homeCatalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
    }.toSet()

    val heroOnlyCatalogs = if (heroCatalogKeys.isNotEmpty()) {
        addons.flatMap { addon ->
            addon.catalogs
                .filter { catalog ->
                    val key = homeCatalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
                    key in heroCatalogKeys && key !in alreadyLoadingKeys && !catalog.isSearchOnlyCatalog()
                }
                .map { catalog -> addon to catalog }
        }
    } else {
        emptyList()
    }

    val eagerHomeCatalogs = if (homeLayout == HomeLayout.GRID) {
        catalogsToLoad.take(GRID_PREFETCH_CAP)
    } else {
        catalogsToLoad.filterIndexed { index, (addon, catalog) ->
            index < eagerCount ||
                homeCatalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id) in heroCatalogKeys
        }
    }

    return eagerHomeCatalogs + heroOnlyCatalogs
}

private fun isHomeCatalogDisabled(
    disabledHomeCatalogKeys: Set<String>,
    addonBaseUrl: String,
    addonId: String,
    type: String,
    catalogId: String,
    catalogName: String
): Boolean {
    val typeKey = type.trim().lowercase()
    val disableKey = "${addonBaseUrl}_${typeKey}_${catalogId}_${catalogName}"
    if (disableKey in disabledHomeCatalogKeys) return true
    return homeCatalogKey(addonId, type, catalogId) in disabledHomeCatalogKeys
}

private fun homeCatalogKey(addonId: String, type: String, catalogId: String): String {
    return "${addonId}_${type.trim().lowercase()}_${catalogId}"
}

@Singleton
class HomeCatalogPrefetcher @Inject constructor(
    private val profileManager: ProfileManager,
    private val addonRepository: AddonRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val catalogRepository: CatalogRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)

    fun startIfNeeded() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                profileManager.activeProfileReady.first { it }
                val activeProfileAtStart = profileManager.activeProfileId.value
                val addonsLoaded = withTimeoutOrNull(PREFETCH_ADDONS_TIMEOUT_MS) {
                    addonRepository.installedAddonsLoaded.first { it }
                } ?: return@launch
                if (!addonsLoaded) return@launch
                val addons = addonRepository.getInstalledAddons().first().enabledAddons()
                if (addons.isEmpty()) return@launch

                val (layout, disabledKeys, heroKeys) = coroutineScope {
                    val layoutDeferred = async { layoutPreferenceDataStore.selectedLayout.first() }
                    val disabledDeferred = async { layoutPreferenceDataStore.disabledHomeCatalogKeys.first().toSet() }
                    val heroDeferred = async { layoutPreferenceDataStore.heroCatalogSelections.first().toSet() }
                    Triple(layoutDeferred.await(), disabledDeferred.await(), heroDeferred.await())
                }
                if (profileManager.activeProfileId.value != activeProfileAtStart) return@launch

                val eagerCatalogs = selectEagerHomeCatalogs(
                    addons = addons,
                    disabledHomeCatalogKeys = disabledKeys,
                    heroCatalogKeys = heroKeys,
                    homeLayout = layout
                )
                eagerCatalogs.forEach { (addon, catalog) ->
                    if (ServerCatalog.isServerAddon(addon.baseUrl)) return@forEach
                    catalogRepository.prefetchCatalog(
                        addonBaseUrl = addon.baseUrl,
                        addonId = addon.id,
                        addonName = addon.displayName,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        type = catalog.apiType,
                        skipStep = catalog.skipStep(),
                        supportsSkip = catalog.supportsExtra("skip")
                    )
                }
                Log.d(HomeViewModel.TAG, "Prefetched ${eagerCatalogs.size} eager home catalogs")
            }.onFailure { error ->
                Log.w(HomeViewModel.TAG, "Home catalog prefetcher failed", error)
            }
        }
    }
}
