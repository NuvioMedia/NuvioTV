package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.catalogTypeKey
import com.nuvio.tv.domain.model.catalogRowLegacyKey
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.model.isHomeRequestEligible
import kotlinx.coroutines.Job

internal fun HomeViewModel.catalogKey(addonId: String, type: String, catalogId: String): String {
    return catalogRowLegacyKey(addonId, type, catalogId)
}

internal fun HomeViewModel.buildHomeCatalogLoadSignature(addons: List<Addon>): String {
    val addonCatalogSignature = addons
        .flatMap { addon ->
            addon.catalogs.map { catalog ->
                val extraSignature = catalog.extra.joinToString(";") { extra ->
                    listOf(
                        extra.name,
                        extra.isRequired.toString(),
                        extra.options.orEmpty().joinToString("|"),
                        extra.defaultValue.orEmpty(),
                        extra.optionsLimit?.toString().orEmpty()
                    ).joinToString(":")
                }
                listOf(
                    addon.id,
                    addon.baseUrl,
                    addon.version,
                    addon.configVersion?.toString().orEmpty(),
                    addon.manifestLanguage.orEmpty(),
                    addon.rawTypes.joinToString("|"),
                    addon.resources.joinToString("|") { resource ->
                        listOf(
                            resource.name,
                            resource.types.joinToString("/"),
                            resource.idPrefixes.orEmpty().joinToString("/")
                        ).joinToString(":")
                    },
                    addon.idPrefixes.joinToString("|"),
                    catalog.apiType,
                    catalog.id,
                    catalog.name,
                    catalog.showInHome.toString(),
                    catalog.hasExplicitShowInHome.toString(),
                    catalog.pageSize?.toString().orEmpty(),
                    catalog.extraSupported.joinToString("|"),
                    catalog.extraRequired.joinToString("|"),
                    extraSignature
                ).joinToString("|")
            }
        }
        .sorted()
        .joinToString(separator = ",")
    val disabledSignature = disabledHomeCatalogKeys
        .asSequence()
        .sorted()
        .joinToString(separator = ",")
    return "$addonCatalogSignature::$disabledSignature"
}

internal fun HomeViewModel.registerCatalogLoadJob(job: Job) {
    synchronized(activeCatalogLoadJobs) {
        activeCatalogLoadJobs.add(job)
    }
    job.invokeOnCompletion {
        synchronized(activeCatalogLoadJobs) {
            activeCatalogLoadJobs.remove(job)
        }
    }
}

internal fun HomeViewModel.cancelInFlightCatalogLoads() {
    val jobsToCancel = synchronized(activeCatalogLoadJobs) {
        activeCatalogLoadJobs.toList().also { activeCatalogLoadJobs.clear() }
    }
    jobsToCancel.forEach { it.cancel() }
}

private fun HomeViewModel.reindexCatalogRow(
    key: String,
    previousRow: CatalogRow?,
    updatedRow: CatalogRow?
) {
    previousRow?.items?.forEach { item ->
        val keys = catalogItemKeyIndex[item.id] ?: return@forEach
        keys.remove(key)
        if (keys.isEmpty()) {
            catalogItemKeyIndex.remove(item.id)
        }
    }

    updatedRow?.items?.forEach { item ->
        catalogItemKeyIndex.getOrPut(item.id) { LinkedHashSet() }.add(key)
    }
}

internal fun HomeViewModel.hasAnyCatalogRows(): Boolean = synchronized(catalogStateLock) {
    catalogsMap.isNotEmpty()
}

internal fun HomeViewModel.hasRenderableCatalogRows(): Boolean = synchronized(catalogStateLock) {
    catalogsMap.values.any { it.items.isNotEmpty() }
}

internal fun HomeViewModel.isCatalogOrderEmpty(): Boolean = synchronized(catalogStateLock) {
    catalogOrder.isEmpty()
}

internal fun HomeViewModel.hasCatalogOrderEntries(): Boolean = synchronized(catalogStateLock) {
    catalogOrder.isNotEmpty()
}

internal fun HomeViewModel.readCatalogRow(key: String): CatalogRow? = synchronized(catalogStateLock) {
    catalogsMap[key]
}

internal fun MetaPreview.fillMissingMetadataFrom(other: MetaPreview): MetaPreview {
    val resolvedMdbRatings = mdbListRatings ?: other.mdbListRatings
    val resolvedMdbOrder = if (mdbListRatings != null) mdbListRatingOrder else other.mdbListRatingOrder
    val resolvedImdbRating = imdbRating ?: other.mdbListRatings?.imdb?.toFloat() ?: other.imdbRating
    return copy(
        background = background?.takeIf { it.isNotBlank() } ?: other.background,
        logo = logo?.takeIf { it.isNotBlank() } ?: other.logo,
        description = description?.takeIf { it.isNotBlank() } ?: other.description,
        imdbRating = resolvedImdbRating,
        genres = genres.ifEmpty { other.genres },
        runtime = runtime?.takeIf { it.isNotBlank() } ?: other.runtime,
        status = status?.takeIf { it.isNotBlank() } ?: other.status,
        ageRating = ageRating?.takeIf { it.isNotBlank() } ?: other.ageRating,
        language = language?.takeIf { it.isNotBlank() } ?: other.language,
        country = country?.takeIf { it.isNotBlank() } ?: other.country,
        seasonCount = seasonCount ?: other.seasonCount,
        trailerYtIds = trailerYtIds.ifEmpty { other.trailerYtIds },
        trailerUrls = trailerUrls.ifEmpty { other.trailerUrls },
        mdbListRatings = resolvedMdbRatings,
        mdbListRatingOrder = resolvedMdbOrder
    )
}

internal fun MetaPreview.preserveEnrichedFieldsFrom(
    source: MetaPreview,
    includeContentEnrichment: Boolean
): MetaPreview {
    val withRatings = if (mdbListRatings == null && source.mdbListRatings != null) {
        copy(
            mdbListRatings = source.mdbListRatings,
            mdbListRatingOrder = source.mdbListRatingOrder,
            imdbRating = source.mdbListRatings.imdb?.toFloat() ?: imdbRating
        )
    } else {
        this
    }
    if (!includeContentEnrichment) {
        return withRatings.copy(
            ageRating = withRatings.ageRating?.takeIf { it.isNotBlank() } ?: source.ageRating,
            language = withRatings.language?.takeIf { it.isNotBlank() } ?: source.language,
            country = withRatings.country?.takeIf { it.isNotBlank() } ?: source.country,
            status = withRatings.status?.takeIf { it.isNotBlank() } ?: source.status,
            runtime = withRatings.runtime?.takeIf { it.isNotBlank() } ?: source.runtime,
            seasonCount = withRatings.seasonCount ?: source.seasonCount
        )
    }
    return withRatings.copy(
        background = source.background?.takeIf { it.isNotBlank() } ?: withRatings.background,
        logo = source.logo?.takeIf { it.isNotBlank() } ?: withRatings.logo,
        description = source.description?.takeIf { it.isNotBlank() } ?: withRatings.description,
        imdbRating = withRatings.imdbRating ?: source.imdbRating,
        genres = source.genres.ifEmpty { withRatings.genres },
        runtime = source.runtime?.takeIf { it.isNotBlank() } ?: withRatings.runtime,
        status = source.status?.takeIf { it.isNotBlank() } ?: withRatings.status,
        ageRating = source.ageRating?.takeIf { it.isNotBlank() } ?: withRatings.ageRating,
        language = source.language?.takeIf { it.isNotBlank() } ?: withRatings.language,
        country = source.country?.takeIf { it.isNotBlank() } ?: withRatings.country,
        seasonCount = source.seasonCount ?: withRatings.seasonCount,
        trailerYtIds = source.trailerYtIds.ifEmpty { withRatings.trailerYtIds },
        trailerUrls = source.trailerUrls.ifEmpty { withRatings.trailerUrls }
    )
}

internal fun HomeViewModel.replaceCatalogRow(key: String, row: CatalogRow) {
    val enrichedSnapshot = _enrichedPreviews.value
    synchronized(catalogStateLock) {
        val previousRow = catalogsMap[key]
        val previousById = previousRow?.items?.associateBy { it.id }
        val mergedItems = row.items.map { newItem ->
            val prev = previousById?.get(newItem.id)
            val enriched = enrichedSnapshot[newItem.id]
            val hasMergedEnrichment = newItem.id in enrichmentMergedIds
            var merged = newItem
            if (enriched != null) {
                merged = merged.preserveEnrichedFieldsFrom(
                    source = enriched,
                    includeContentEnrichment = hasMergedEnrichment
                )
            }
            if (prev != null) {
                merged = merged.preserveEnrichedFieldsFrom(
                    source = prev,
                    includeContentEnrichment = hasMergedEnrichment
                )
            }
            merged
        }
        val mergedRow = if (mergedItems != row.items) row.copy(items = mergedItems) else row
        catalogsMap.put(key, mergedRow)
        reindexCatalogRow(key, previousRow, mergedRow)
    }
}

internal inline fun HomeViewModel.updateCatalogRow(
    key: String,
    transform: (CatalogRow) -> CatalogRow
): CatalogRow? {
    return synchronized(catalogStateLock) {
        val currentRow = catalogsMap[key] ?: return@synchronized null
        val updatedRow = transform(currentRow)
        if (updatedRow != currentRow) {
            catalogsMap[key] = updatedRow
            reindexCatalogRow(key, currentRow, updatedRow)
        }
        updatedRow
    }
}

internal fun HomeViewModel.clearCatalogData() {
    synchronized(catalogStateLock) {
        catalogsMap.clear()
        catalogItemKeyIndex.clear()
        truncatedRowCache.clear()
        pendingLazyCatalogs.clear()
        placeholderDescriptors.clear()
    }
    lazyLoadRequestedKeys.clear()
}

internal fun HomeViewModel.snapshotCatalogKeys(): Set<String> = synchronized(catalogStateLock) {
    catalogsMap.keys.toSet()
}

internal fun HomeViewModel.snapshotCatalogState(): Pair<List<String>, Map<String, CatalogRow>> = synchronized(catalogStateLock) {
    catalogOrder.toList() to catalogsMap.toMap()
}

// A title can be in several rows with different data: prefer the row the user is on,
// while carrying forward any missing metadata or ratings already present on sibling rows.
internal fun HomeViewModel.findCatalogItemById(itemId: String): MetaPreview? = synchronized(catalogStateLock) {
    val rows = catalogItemKeyIndex[itemId]?.toList().orEmpty().mapNotNull { catalogsMap[it] }
    val focusedRow = liveFocusedRowKey?.let { key -> rows.firstOrNull { it.stableKey() == key } }
    val candidates = (listOfNotNull(focusedRow) + rows)
        .distinct()
        .mapNotNull { row -> row.items.firstOrNull { it.id == itemId } }
    val primary = candidates.firstOrNull() ?: return@synchronized null
    candidates.drop(1).fold(primary) { acc, sibling -> acc.fillMissingMetadataFrom(sibling) }
}

internal inline fun HomeViewModel.updateIndexedCatalogItem(
    itemId: String,
    transform: (MetaPreview) -> MetaPreview
): Boolean {
    return synchronized(catalogStateLock) {
        val rowKeys = catalogItemKeyIndex[itemId]?.toList().orEmpty()
        var changed = false

        rowKeys.forEach { key ->
            val row = catalogsMap[key] ?: return@forEach
            val itemIndex = row.items.indexOfFirst { it.id == itemId }
            if (itemIndex < 0) return@forEach

            val updatedItem = transform(row.items[itemIndex])
            if (updatedItem == row.items[itemIndex]) return@forEach

            val mutableItems = row.items.toMutableList()
            mutableItems[itemIndex] = updatedItem
            catalogsMap[key] = row.copy(items = mutableItems)
            truncatedRowCache.remove(key)
            changed = true
        }

        changed
    }
}

internal fun HomeViewModel.getTruncatedRowCacheEntry(key: String): HomeViewModel.TruncatedRowCacheEntry? = synchronized(catalogStateLock) {
    truncatedRowCache[key]
}

internal fun HomeViewModel.putTruncatedRowCacheEntry(key: String, entry: HomeViewModel.TruncatedRowCacheEntry) {
    synchronized(catalogStateLock) {
        truncatedRowCache[key] = entry
    }
}

internal fun HomeViewModel.removeTruncatedRowCacheEntry(key: String) {
    synchronized(catalogStateLock) {
        truncatedRowCache.remove(key)
    }
}

internal fun HomeViewModel.rebuildCatalogOrder(addons: List<Addon>) {
    val defaultOrder = buildDefaultCatalogOrder(addons)
    val collectionKeys = collectionsCache.map { "collection_${it.id}" }
    val allAvailable = (defaultOrder + collectionKeys).toSet()

    if (followAddonsOrderEnabled) {
        // In follow addons order mode, addon catalogs always stay in manifest order.
        // Collections are positioned based on their relative position in saved order.
        val savedValid = homeCatalogOrderKeys
            .asSequence()
            .filter { it in allAvailable }
            .distinct()
            .toList()

        val collectionKeysSet = collectionKeys.toSet()

        if (savedValid.isNotEmpty()) {
            val result = mutableListOf<String>()
            var addonPointer = 0

            for (savedKey in savedValid) {
                if (savedKey in collectionKeysSet) {
                    result.add(savedKey)
                } else {
                    // Addon catalog - advance manifest pointer to include all up to this one
                    val targetIdx = defaultOrder.indexOf(savedKey)
                    if (targetIdx >= 0) {
                        while (addonPointer <= targetIdx) {
                            val ak = defaultOrder[addonPointer]
                            if (ak !in result) {
                                result.add(ak)
                            }
                            addonPointer++
                        }
                    }
                }
            }
            // Append remaining addon keys
            while (addonPointer < defaultOrder.size) {
                val ak = defaultOrder[addonPointer]
                if (ak !in result) {
                    result.add(ak)
                }
                addonPointer++
            }
            // Append any collections not in saved order
            for (ck in collectionKeys) {
                if (ck !in result) {
                    result.add(ck)
                }
            }

            // Normalize: push collections that ended up mid-addon-block to the block boundary
            val addonKeyToOwner = buildAddonKeyOwnerMap(addons)
            val normalized = normalizeCollectionBoundaries(result, addonKeyToOwner)

            synchronized(catalogStateLock) {
                catalogOrder.clear()
                catalogOrder.addAll(normalized)
            }
        } else {
            // No saved order - manifest order + collections at end
            synchronized(catalogStateLock) {
                catalogOrder.clear()
                catalogOrder.addAll(defaultOrder + collectionKeys)
            }
        }
    } else {
        val savedValid = homeCatalogOrderKeys
            .asSequence()
            .filter { it in allAvailable }
            .distinct()
            .toList()

        val savedSet = savedValid.toSet()
        val unsavedCatalogs = defaultOrder.filterNot { it in savedSet }
        val unsavedCollections = collectionKeys.filterNot { it in savedSet }
        val mergedOrder = savedValid + unsavedCatalogs + unsavedCollections

        synchronized(catalogStateLock) {
            catalogOrder.clear()
            catalogOrder.addAll(mergedOrder)
        }
    }
}

private fun HomeViewModel.buildDefaultCatalogOrder(addons: List<Addon>): List<String> {
    val orderedKeys = mutableListOf<String>()
    addons.forEach { addon ->
        addon.catalogs
            .filterNot {
                !it.shouldShowOnHome() || isCatalogDisabled(
                    addonBaseUrl = addon.baseUrl,
                    addonId = addon.id,
                    type = it.apiType,
                    catalogId = it.id,
                    catalogName = it.name
                )
            }
            .forEach { catalog ->
                val key = catalogKey(
                    addonId = addon.id,
                    type = catalog.apiType,
                    catalogId = catalog.id
                )
                if (key !in orderedKeys) {
                    orderedKeys.add(key)
                }
            }
    }
    return orderedKeys
}

internal fun HomeViewModel.isCatalogDisabled(
    addonBaseUrl: String,
    addonId: String,
    type: String,
    catalogId: String,
    catalogName: String
): Boolean = isHomeCatalogDisabled(
    disabledHomeCatalogKeys = disabledHomeCatalogKeys,
    addonBaseUrl = addonBaseUrl,
    addonId = addonId,
    type = type,
    catalogId = catalogId,
    catalogName = catalogName
)

internal fun HomeViewModel.disableCatalogKey(
    addonBaseUrl: String,
    type: String,
    catalogId: String,
    catalogName: String
): String = disableHomeCatalogKey(addonBaseUrl, type, catalogId, catalogName)

internal fun disableHomeCatalogKey(
    addonBaseUrl: String,
    type: String,
    catalogId: String,
    catalogName: String
): String {
    return "${addonBaseUrl}_${catalogTypeKey(type)}_${catalogId}_${catalogName}"
}

internal fun isHomeCatalogDisabled(
    disabledHomeCatalogKeys: Set<String>,
    addonBaseUrl: String,
    addonId: String,
    type: String,
    catalogId: String,
    catalogName: String
): Boolean {
    if (disableHomeCatalogKey(addonBaseUrl, type, catalogId, catalogName) in disabledHomeCatalogKeys) {
        return true
    }
    // Backward compatibility with previously stored keys.
    return catalogRowLegacyKey(addonId, type, catalogId) in disabledHomeCatalogKeys
}

internal fun collectHomeCatalogsToLoad(
    addons: List<Addon>,
    disabledHomeCatalogKeys: Set<String>,
    heroCatalogKeys: Set<String>
): Pair<List<Pair<Addon, CatalogDescriptor>>, List<Pair<Addon, CatalogDescriptor>>> {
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
        catalogRowLegacyKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
    }.toSet()

    val heroOnlyCatalogs = if (heroCatalogKeys.isNotEmpty()) {
        addons.flatMap { addon ->
            addon.catalogs
                .filter { catalog ->
                    val key = catalogRowLegacyKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
                    key in heroCatalogKeys &&
                        key !in alreadyLoadingKeys &&
                        catalog.isHomeRequestEligible()
                }
                .map { catalog -> addon to catalog }
        }
    } else {
        emptyList()
    }

    return catalogsToLoad to heroOnlyCatalogs
}

internal fun splitEagerHomeCatalogs(
    catalogsToLoad: List<Pair<Addon, CatalogDescriptor>>,
    heroCatalogKeys: Set<String>,
    homeLayout: HomeLayout,
    eagerCount: Int = HOME_EAGER_CATALOG_COUNT,
    gridEagerLimit: Int? = null
): Pair<List<Pair<Addon, CatalogDescriptor>>, List<Pair<Addon, CatalogDescriptor>>> {
    return if (homeLayout == HomeLayout.GRID) {
        if (gridEagerLimit != null) {
            catalogsToLoad.take(gridEagerLimit) to catalogsToLoad.drop(gridEagerLimit)
        } else {
            catalogsToLoad to emptyList()
        }
    } else {
        catalogsToLoad.withIndex()
            .partition { (index, entry) ->
                val (addon, catalog) = entry
                index < eagerCount ||
                    catalogRowLegacyKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id) in heroCatalogKeys
            }
            .let { (eager, lazy) -> eager.map { it.value } to lazy.map { it.value } }
    }
}

internal fun CatalogDescriptor.shouldShowOnHome(): Boolean {
    if (isSearchOnlyCatalog()) return false
    if (hasExplicitShowInHome) return showInHome
    return isHomeRequestEligible()
}

internal fun MetaPreview.hasHeroArtwork(): Boolean {
    return !background.isNullOrBlank()
}

private val CATALOG_YEAR_REGEX = Regex("\\b(19|20)\\d{2}\\b")

internal fun HomeViewModel.extractYear(releaseInfo: String?): String? {
    if (releaseInfo.isNullOrBlank()) return null
    return CATALOG_YEAR_REGEX.find(releaseInfo)?.value
}

private fun buildAddonKeyOwnerMap(addons: List<Addon>): Map<String, String> {
    val map = mutableMapOf<String, String>()
    addons.forEach { addon ->
        addon.catalogs.forEach { catalog ->
            val key = catalogRowLegacyKey(addon.id, catalog.apiType, catalog.id)
            map[key] = addon.id
        }
    }
    return map
}

private fun normalizeCollectionBoundaries(
    order: List<String>,
    addonKeyToOwner: Map<String, String>
): List<String> {
    val result = order.toMutableList()
    var changed = true
    while (changed) {
        changed = false
        var i = 0
        while (i < result.size) {
            val key = result[i]
            if (!key.startsWith("collection_")) {
                i++
                continue
            }
            val prevOwner = findOwnerBefore(result, i, addonKeyToOwner)
            val nextOwner = findOwnerAfter(result, i, addonKeyToOwner)
            if (prevOwner != null && nextOwner != null && prevOwner == nextOwner) {
                // Collection is mid-block, push to end of this addon block
                result.removeAt(i)
                var insertPos = i
                while (insertPos < result.size &&
                    !result[insertPos].startsWith("collection_") &&
                    addonKeyToOwner[result[insertPos]] == prevOwner
                ) {
                    insertPos++
                }
                result.add(insertPos, key)
                if (insertPos != i) changed = true
                i++
            } else {
                i++
            }
        }
    }
    return result
}

private fun findOwnerBefore(order: List<String>, index: Int, owners: Map<String, String>): String? {
    for (j in index - 1 downTo 0) {
        if (!order[j].startsWith("collection_")) return owners[order[j]]
    }
    return null
}

private fun findOwnerAfter(order: List<String>, index: Int, owners: Map<String, String>): String? {
    for (j in index + 1 until order.size) {
        if (!order[j].startsWith("collection_")) return owners[order[j]]
    }
    return null
}
