package com.nuvio.tv.data.repository

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.network.safeApiCall
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.mapper.toDomainOrNull
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.data.mediaserver.messageRes
import com.nuvio.tv.data.mediaserver.serverFailure
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.repository.CatalogRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CatalogRepositoryImpl(
    private val context: Context,
    private val api: AddonApi,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val serverCatalog: ServerCatalog,
    private val activeProfileIdFlow: StateFlow<Int>? = null
) : CatalogRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        api: AddonApi,
        layoutPreferenceDataStore: LayoutPreferenceDataStore,
        serverCatalog: ServerCatalog,
        profileManager: ProfileManager
    ) : this(
        context = context,
        api = api,
        layoutPreferenceDataStore = layoutPreferenceDataStore,
        serverCatalog = serverCatalog,
        activeProfileIdFlow = profileManager.activeProfileId
    )

    companion object {
        private const val TAG = "CatalogRepository"
        private const val PREFETCH_TTL_MS = 30_000L
        private const val MAX_PREFETCH_CONCURRENCY = 3
    }

    private data class PrefetchedCatalogEntry(
        val createdAtMs: Long,
        val deferred: Deferred<NetworkResult<CatalogRow>>
    )

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchSemaphore = Semaphore(MAX_PREFETCH_CONCURRENCY)
    private val prefetchedCatalogs = ConcurrentHashMap<String, PrefetchedCatalogEntry>()

    init {
        activeProfileIdFlow?.let { flow ->
            prefetchScope.launch {
                flow.drop(1).collect {
                    clearPrefetchedCatalogs()
                }
            }
        }
    }

    private fun prefetchCacheKey(url: String, posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen): String {
        val profileId = activeProfileIdFlow?.value ?: 1
        return "$profileId|$url|${posterScreen.name}"
    }

    private fun evictExpiredPrefetches(nowMs: Long) {
        val iterator = prefetchedCatalogs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.deferred.isCancelled || nowMs - entry.createdAtMs > PREFETCH_TTL_MS) {
                iterator.remove()
                entry.deferred.cancel()
            }
        }
    }

    override fun prefetchCatalog(
        addonBaseUrl: String,
        addonId: String,
        addonName: String,
        catalogId: String,
        catalogName: String,
        type: String,
        skipStep: Int,
        supportsSkip: Boolean,
        posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen
    ) {
        if (ServerCatalog.isServerAddon(addonBaseUrl)) return
        val url = buildCatalogUrl(addonBaseUrl, type, catalogId, skip = 0, extraArgs = emptyMap())
        val now = SystemClock.elapsedRealtime()
        evictExpiredPrefetches(now)
        val cacheKey = prefetchCacheKey(url, posterScreen)
        val existing = prefetchedCatalogs[cacheKey]
        if (existing != null && !existing.deferred.isCancelled && now - existing.createdAtMs <= PREFETCH_TTL_MS) {
            return
        }
        val deferred = prefetchScope.async {
            prefetchSemaphore.withPermit {
                fetchRemoteCatalog(
                    url = url,
                    addonBaseUrl = addonBaseUrl,
                    addonId = addonId,
                    addonName = addonName,
                    catalogId = catalogId,
                    catalogName = catalogName,
                    type = type,
                    skip = 0,
                    skipStep = skipStep,
                    extraArgs = emptyMap(),
                    supportsSkip = supportsSkip,
                    posterScreen = posterScreen
                )
            }
        }
        val previous = prefetchedCatalogs.put(cacheKey, PrefetchedCatalogEntry(now, deferred))
        previous?.deferred?.cancel()
    }

    override fun clearPrefetchedCatalogs() {
        val entries = prefetchedCatalogs.values.toList()
        prefetchedCatalogs.clear()
        entries.forEach { it.deferred.cancel() }
    }

    override fun getCatalog(
        addonBaseUrl: String,
        addonId: String,
        addonName: String,
        catalogId: String,
        catalogName: String,
        type: String,
        skip: Int,
        skipStep: Int,
        extraArgs: Map<String, String>,
        supportsSkip: Boolean,
        posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen
    ): Flow<NetworkResult<CatalogRow>> = getCatalog(
        addonBaseUrl = addonBaseUrl,
        addonId = addonId,
        addonName = addonName,
        catalogId = catalogId,
        catalogName = catalogName,
        type = type,
        skip = skip,
        skipStep = skipStep,
        extraArgs = extraArgs,
        supportsSkip = supportsSkip,
        posterScreen = posterScreen,
        bypassPrefetch = false
    )

    override fun getCatalog(
        addonBaseUrl: String,
        addonId: String,
        addonName: String,
        catalogId: String,
        catalogName: String,
        type: String,
        skip: Int,
        skipStep: Int,
        extraArgs: Map<String, String>,
        supportsSkip: Boolean,
        posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen,
        bypassPrefetch: Boolean
    ): Flow<NetworkResult<CatalogRow>> = flow {
        emit(NetworkResult.Loading)

        if (ServerCatalog.isServerAddon(addonBaseUrl)) {
            val row = try {
                serverCatalog.catalog(addonBaseUrl, addonId, addonName, catalogId, catalogName, type, skip, extraArgs)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                emit(NetworkResult.Error(context.getString(error.serverFailure().messageRes())))
                return@flow
            }
            emit(NetworkResult.Success(row))
            return@flow
        }

        val url = buildCatalogUrl(addonBaseUrl, type, catalogId, skip, extraArgs)
        if (!bypassPrefetch && skip == 0 && extraArgs.isEmpty()) {
            val now = SystemClock.elapsedRealtime()
            evictExpiredPrefetches(now)
            val cacheKey = prefetchCacheKey(url, posterScreen)
            val prefetched = prefetchedCatalogs.remove(cacheKey)
            if (prefetched != null &&
                !prefetched.deferred.isCancelled &&
                now - prefetched.createdAtMs <= PREFETCH_TTL_MS
            ) {
                val result = try {
                    prefetched.deferred.await()
                } catch (error: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (result is NetworkResult.Success) {
                    emit(result)
                    return@flow
                }
            }
        }

        val result = fetchRemoteCatalog(
            url = url,
            addonBaseUrl = addonBaseUrl,
            addonId = addonId,
            addonName = addonName,
            catalogId = catalogId,
            catalogName = catalogName,
            type = type,
            skip = skip,
            skipStep = skipStep,
            extraArgs = extraArgs,
            supportsSkip = supportsSkip,
            posterScreen = posterScreen
        )
        if (result !is NetworkResult.Loading) {
            emit(result)
        }
    }

    private suspend fun fetchRemoteCatalog(
        url: String,
        addonBaseUrl: String,
        addonId: String,
        addonName: String,
        catalogId: String,
        catalogName: String,
        type: String,
        skip: Int,
        skipStep: Int,
        extraArgs: Map<String, String>,
        supportsSkip: Boolean,
        posterScreen: com.nuvio.tv.core.poster.CustomPosterScreen
    ): NetworkResult<CatalogRow> {
        Log.d(
            TAG,
            "Fetching catalog addonId=$addonId addonName=$addonName type=$type catalogId=$catalogId skip=$skip skipStep=$skipStep supportsSkip=$supportsSkip url=$url"
        )

        return when (val result = safeApiCall(context) { api.getCatalog(url) }) {
            is NetworkResult.Success -> {
                val rawItemCount = result.data.metas.size
                val posterPattern = layoutPreferenceDataStore.customPosterUrlPattern
                    .let { flow -> flow.first() }
                val enabledScreens = layoutPreferenceDataStore.customPosterEnabledScreens.first()

                val items = result.data.metas
                    .mapNotNull { it?.toDomainOrNull(type, addonBaseUrl) }
                    .distinctBy { it.id }
                    .withCustomPosterUrls(
                        com.nuvio.tv.core.poster.patternForScreen(posterPattern, posterScreen, enabledScreens)
                    )
                Log.d(
                    TAG,
                    "Catalog fetch success addonId=$addonId type=$type catalogId=$catalogId items=${items.size}"
                )

                val catalogRow = CatalogRow(
                    addonId = addonId,
                    addonName = addonName,
                    addonBaseUrl = addonBaseUrl,
                    catalogId = catalogId,
                    catalogName = catalogName,
                    type = ContentType.fromString(type),
                    rawType = type,
                    items = items,
                    isLoading = false,
                    hasMore = supportsSkip && rawItemCount > 0,
                    currentPage = if (skipStep > 0) skip / skipStep else 0,
                    supportsSkip = supportsSkip,
                    skipStep = skipStep,
                    nextSkip = if (supportsSkip && rawItemCount > 0) skip + rawItemCount else skip,
                    extraArgs = extraArgs
                )
                NetworkResult.Success(catalogRow)
            }
            is NetworkResult.Error -> {
                Log.w(
                    TAG,
                    "Catalog fetch failed addonId=$addonId type=$type catalogId=$catalogId code=${result.code} message=${result.message} url=$url"
                )
                result
            }
            NetworkResult.Loading -> NetworkResult.Loading
        }
    }

    private fun buildCatalogUrl(
        baseUrl: String,
        type: String,
        catalogId: String,
        skip: Int,
        extraArgs: Map<String, String>
    ): String {
        val trimmedBase = baseUrl.trimEnd('/')
        val queryStart = trimmedBase.indexOf('?')
        val basePath = if (queryStart >= 0) trimmedBase.substring(0, queryStart).trimEnd('/') else trimmedBase
        val baseQuery = if (queryStart >= 0) trimmedBase.substring(queryStart) else ""

        val catalogPath = if (extraArgs.isEmpty()) {
            if (skip > 0) {
                "$basePath/catalog/$type/$catalogId/skip=$skip.json"
            } else {
                "$basePath/catalog/$type/$catalogId.json"
            }
        } else {
            val allArgs = LinkedHashMap<String, String>()
            allArgs.putAll(extraArgs)

            if (!allArgs.containsKey("skip") && skip > 0) {
                allArgs["skip"] = skip.toString()
            }

            val encodedArgs = allArgs.entries.joinToString("&") { (key, value) ->
                "${encodeArg(key)}=${encodeArg(value)}"
            }

            "$basePath/catalog/$type/$catalogId/$encodedArgs.json"
        }

        return catalogPath + baseQuery
    }

    private fun encodeArg(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
