package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.stableKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private const val ROW_FOCUS_DEBOUNCE_MS = 250L

internal fun HomeViewModel.onFocusedRowChangedForMdbBatch(rowKey: String?) {
    if (rowKey == null) return
    if (!isMdbBatchPrefetchEnabled()) return

    val isFirst = !mdbBatchHasFired
    mdbBatchRowFocusJob?.cancel()
    mdbBatchRowFocusJob = viewModelScope.launch(Dispatchers.IO) {
        if (!isFirst) delay(ROW_FOCUS_DEBOUNCE_MS)
        mdbBatchHasFired = true
        batchFetchRatingsForRowAndNext(rowKey)
    }
}

internal fun HomeViewModel.onCatalogRowItemsChanged(rowKey: String) {
    if (!isMdbBatchPrefetchEnabled()) return

    viewModelScope.launch(Dispatchers.IO) {
        val row = readCatalogRow(rowKey) ?: return@launch
        val newItems = row.items.filter { it.mdbListRatings == null && it.id !in mdbBatchNegativeIds }
        if (newItems.isEmpty()) return@launch
        batchFetchRatingsForItems(newItems)
    }
}

internal suspend fun HomeViewModel.batchFetchRatingsForRowAndNext(focusedRowKey: String) {
    if (focusedRowKey == MODERN_CONTINUE_WATCHING_ROW_KEY ||
        focusedRowKey == MODERN_UPCOMING_ROW_KEY
    ) return

    val itemsToFetch = mutableListOf<MetaPreview>()
    val modernRows = _modernHomePresentation.value.rows.list
    if (_uiState.value.homeLayout == HomeLayout.MODERN && modernRows.isNotEmpty()) {
        val focusedIdx = modernRows.indexOfFirst { it.key == focusedRowKey }
        if (focusedIdx < 0) return

        val targetRowKeys = mutableListOf(focusedRowKey)
        for (i in (focusedIdx + 1) until modernRows.size) {
            val nextRow = modernRows[i]
            if (nextRow.key != MODERN_CONTINUE_WATCHING_ROW_KEY &&
                nextRow.key != MODERN_UPCOMING_ROW_KEY
            ) {
                targetRowKeys.add(nextRow.key)
                break
            }
        }

        for (rk in targetRowKeys) {
            val carouselRow = modernRows.firstOrNull { it.key == rk } ?: continue
            for (carouselItem in carouselRow.items.list) {
                val meta = carouselItem.metaPreview ?: continue
                if (meta.id in mdbBatchNegativeIds) continue
                val current = findCatalogItemById(meta.id)
                if (current?.mdbListRatings != null) continue
                itemsToFetch.add(current ?: meta)
            }
        }
    } else {
        val catalogRows = _uiState.value.catalogRows
        val focusedIdx = catalogRows.indexOfFirst { it.stableKey() == focusedRowKey }
        if (focusedIdx < 0) return

        val targetRows = buildList {
            add(catalogRows[focusedIdx])
            for (i in (focusedIdx + 1) until catalogRows.size) {
                if (catalogRows[i].items.isNotEmpty()) {
                    add(catalogRows[i])
                    break
                }
            }
        }

        for (row in targetRows) {
            for (meta in row.items) {
                if (meta.id in mdbBatchNegativeIds) continue
                val current = findCatalogItemById(meta.id)
                if (current?.mdbListRatings != null) continue
                itemsToFetch.add(current ?: meta)
            }
        }
    }

    if (itemsToFetch.isEmpty()) return
    batchFetchRatingsForItems(itemsToFetch)
}

internal suspend fun HomeViewModel.batchFetchRatingsForItems(items: List<MetaPreview>) {
    if (items.isEmpty()) return
    val batchToken = Any()
    val toFetch = items.distinctBy { it.id }.filter { item ->
        item.id !in mdbBatchNegativeIds && mdbBatchInFlightOwners.putIfAbsent(item.id, batchToken) == null
    }
    if (toFetch.isEmpty()) return

    val completedRatings = ConcurrentHashMap<String, MDBListRatings>()
    try {
        coroutineScope {
            toFetch.map { item ->
                async(Dispatchers.IO) {
                    try {
                        val result = mdbListRepository.getRatingsForMeta(
                            meta = item.toMdbMeta(),
                            fallbackItemId = item.id,
                            fallbackItemType = item.apiType
                        )
                        if (result != null) {
                            completedRatings[item.id] = result.ratings
                        } else {
                            mdbBatchNegativeIds.add(item.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
            }.awaitAll()
        }
    } finally {
        try {
            if (completedRatings.isNotEmpty()) {
                updateCatalogItemsMdbListRatingsBatch(completedRatings.toMap())
            }
        } finally {
            toFetch.forEach { mdbBatchInFlightOwners.remove(it.id, batchToken) }
        }
    }
}

private fun HomeViewModel.isMdbBatchPrefetchEnabled(): Boolean {
    val settings = currentMdbListSettings
    return mdbListRepository.isAvailable(settings) && settings.showOnHero
}

private fun MetaPreview.toMdbMeta(): Meta = Meta(
    id = id,
    type = type,
    name = name,
    poster = poster,
    posterShape = posterShape,
    background = background,
    logo = logo,
    description = description,
    releaseInfo = releaseInfo,
    imdbRating = imdbRating,
    genres = genres,
    runtime = runtime,
    director = director,
    cast = emptyList(),
    videos = emptyList(),
    country = country,
    awards = null,
    language = language,
    links = links
)
