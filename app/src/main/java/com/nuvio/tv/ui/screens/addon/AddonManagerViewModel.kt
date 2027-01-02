package com.nuvio.tv.ui.screens.addon

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.sync.CollectionSyncService
import com.nuvio.tv.core.sync.HomeCatalogSettingsSyncService
import com.nuvio.tv.core.sync.StartupSyncService
import com.nuvio.tv.core.sync.homeCatalogKey
import com.nuvio.tv.core.sync.homeLegacyDisabledCatalogKey
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.server.AddonConfigServer
import com.nuvio.tv.core.server.AddonInfo
import com.nuvio.tv.core.server.AddonWebConfigMode
import com.nuvio.tv.core.server.CatalogInfo
import com.nuvio.tv.core.server.CatalogSourceInfo
import com.nuvio.tv.core.server.CollectionInfo
import com.nuvio.tv.core.server.CollectionSourceInfo
import com.nuvio.tv.core.server.DeviceIpAddress
import com.nuvio.tv.core.server.FolderInfo
import com.nuvio.tv.core.server.PageState
import com.nuvio.tv.core.server.PendingAddonChange
import com.nuvio.tv.core.server.TmdbFiltersInfo
import com.nuvio.tv.core.server.TmdbSourceMetadataInfo
import com.nuvio.tv.core.server.TmdbSourceMetadataRequest
import com.nuvio.tv.core.server.TmdbSourceSearchRequest
import com.nuvio.tv.core.server.TmdbSourceSearchResultInfo
import com.nuvio.tv.core.server.TraktSourceMetadataInfo
import com.nuvio.tv.core.server.TraktSourceMetadataRequest
import com.nuvio.tv.core.server.TraktSourceSearchRequest
import com.nuvio.tv.core.server.TraktSourceSearchResultInfo
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbCollectionSourceResolver
import com.nuvio.tv.core.trakt.TraktPublicListSourceResolver
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import com.nuvio.tv.core.util.readAppLogoBytes
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.repository.TrackingAddonConsentController
import com.nuvio.tv.data.repository.isTrackingAddon
import com.nuvio.tv.data.local.ExperienceModeDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.repository.AddonHealthChecker
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import com.nuvio.tv.domain.model.TraktCollectionSource
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.AddonRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltViewModel
class AddonManagerViewModel @Inject constructor(
    private val addonRepository: AddonRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val experienceModeDataStore: ExperienceModeDataStore,
    private val collectionsDataStore: CollectionsDataStore,
    private val collectionSyncService: CollectionSyncService,
    private val homeCatalogSettingsSyncService: HomeCatalogSettingsSyncService,
    private val startupSyncService: StartupSyncService,
    private val profileManager: ProfileManager,
    private val tmdbCollectionSourceResolver: TmdbCollectionSourceResolver,
    private val traktPublicListSourceResolver: TraktPublicListSourceResolver,
    private val usenetSourceSettings: UsenetSourceSettings,
    private val trackingAddonConsentController: TrackingAddonConsentController,
    private val addonHealthChecker: AddonHealthChecker,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddonManagerUiState())
    private var addedAddonsFetch: Pair<String, Deferred<Map<String, Addon?>>>? = null
    val uiState: StateFlow<AddonManagerUiState> = _uiState.asStateFlow()
    val experienceMode = experienceModeDataStore.mode

    val isReadOnly: Boolean
        get() {
            return AddonManagementAccess.isReadOnly(profileManager.activeProfile)
        }

    val webConfigMode: AddonWebConfigMode
        get() = webConfigMode(ExperienceMode.ADVANCED)

    fun webConfigMode(mode: ExperienceMode): AddonWebConfigMode {
        return AddonManagementAccess.webConfigMode(profileManager.activeProfile, mode)
    }

    private var server: AddonConfigServer? = null
    private val logoBytes: ByteArray? by lazy { context.readAppLogoBytes() }
    private var homeCatalogOrderKeys: List<String> = emptyList()
    private var disabledHomeCatalogKeys: Set<String> = emptySet()
    private var followAddonsOrderEnabled: Boolean = false
    private var currentCollections: List<Collection> = emptyList()
    private var addonDraftOrder: List<String>? = null
    private var addonMoveBaseline: List<String>? = null
    private var pendingAddonOrder: List<String>? = null
    private var addonPersistGeneration: Int = 0

    init {
        observeInstalledAddons()
        observeBuiltInUsenet()
        observeCatalogPreferences()
        observeCollections()
    }

    fun requestAddonSyncNow() {
        startupSyncService.requestAddonSyncNow()
    }

    /** Runs in the caller's scope, so leaving the addon list stops the check. */
    suspend fun checkAddons(baseUrls: Set<String>) {
        addonHealthChecker.check(baseUrls, _uiState.value.addonProblems).collect { problems ->
            _uiState.update { it.copy(addonProblems = problems) }
        }
    }

    fun onInstallUrlChange(url: String) {
        _uiState.update { it.copy(installUrl = url, error = null) }
    }

    fun clearTransientMessage() {
        _uiState.update { it.copy(transientMessage = null, transientMessageIsError = false) }
    }

    fun installAddon() {
        val rawUrl = uiState.value.installUrl.trim()
        if (rawUrl.isBlank()) {
            val message = context.getString(R.string.addon_error_invalid_url)
            _uiState.update {
                it.copy(
                    error = message,
                    transientMessage = message,
                    transientMessageIsError = true
                )
            }
            return
        }

        val normalizedUrl = normalizeAddonUrl(rawUrl)
        if (normalizedUrl == null) {
            val message = context.getString(R.string.addon_error_invalid_scheme)
            _uiState.update {
                it.copy(
                    error = message,
                    transientMessage = message,
                    transientMessageIsError = true
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isInstalling = true, error = null, transientMessage = null) }

            when (val result = addonRepository.fetchAddon(normalizedUrl)) {
                is NetworkResult.Success -> {
                    if (result.data.isTrackingAddon) {
                        val decision = trackingAddonConsentController.request(normalizedUrl, result.data)
                        _uiState.update { it.copy(isInstalling = false) }
                        if (decision.await()) {
                            _uiState.update { it.copy(installUrl = "") }
                        }
                        return@launch
                    }
                    addonRepository.addAddon(normalizedUrl)
                    val addonName = result.data.displayName.ifBlank { result.data.baseUrl }
                    _uiState.update {
                        it.copy(
                            isInstalling = false,
                            installUrl = "",
                            transientMessage = context.getString(R.string.addon_install_success, addonName),
                            transientMessageIsError = false
                        )
                    }
                }
                is NetworkResult.Error -> {
                    val message = result.message
                    _uiState.update {
                        it.copy(
                            isInstalling = false,
                            error = message,
                            transientMessage = message,
                            transientMessageIsError = true
                        )
                    }
                }
                NetworkResult.Loading -> {
                    _uiState.update { it.copy(isInstalling = true) }
                }
            }
        }
    }

    private fun normalizeAddonUrl(input: String): String? {
        var trimmed = input.trim()
        if (trimmed.startsWith("stremio://")) {
            trimmed = trimmed.replaceFirst("stremio://", "https://")
        }
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return null
        }

        val withoutManifest = if (trimmed.endsWith("/manifest.json")) {
            trimmed.removeSuffix("/manifest.json")
        } else {
            trimmed
        }

        return withoutManifest.trimEnd('/')
    }

    private fun normalizeUrlForComparison(url: String): String {
        return url.trim().trimEnd('/').lowercase()
    }

    fun removeAddon(baseUrl: String) {
        pendingAddonOrder = null
        viewModelScope.launch {
            addonRepository.removeAddon(baseUrl)
        }
    }

    fun setAddonEnabled(baseUrl: String, enabled: Boolean) {
        viewModelScope.launch {
            addonRepository.setAddonEnabled(baseUrl, enabled)
        }
    }

    /** The screen shows the first-use notice before switching on, so switching on accepts it. */
    fun setBuiltInUsenetEnabled(enabled: Boolean) {
        updateBuiltInUsenet { it.copy(enabled = enabled, firstUseAccepted = it.firstUseAccepted || enabled) }
    }

    private fun updateBuiltInUsenet(
        profileId: Int = profileManager.activeProfileId.value,
        change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration
    ): Boolean {
        if (isReadOnly) return false
        return runCatching {
            val current = usenetSourceSettings.read(profileId)
            val updated = change(current)
            if (updated != current) usenetSourceSettings.update(updated, profileId)
            if (profileManager.activeProfileId.value == profileId) {
                _uiState.update { it.copy(builtInUsenet = updated.toBuiltInUsenetRow()) }
            }
        }.isSuccess
    }

    fun enterAddonMoveMode(key: String) {
        val state = _uiState.value
        val current = state.addonOrderKeys
        if (state.movingAddonKey != null || current.size <= 1 || key !in current) return
        pendingAddonOrder = null
        addonMoveBaseline = current
        addonDraftOrder = current
        _uiState.update { it.copy(movingAddonKey = key) }
    }

    fun moveAddonDuringDrag(key: String, direction: Int): Int? {
        val draft = addonDraftOrder ?: return null
        if (key != _uiState.value.movingAddonKey) return null
        val fromIndex = draft.indexOf(key)
        val toIndex = fromIndex + direction
        if (fromIndex < 0 || toIndex !in draft.indices) return null
        val reordered = draft.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        addonDraftOrder = reordered
        _uiState.update { state ->
            state.copy(
                installedAddons = orderAddonsByKeys(state.installedAddons, reordered),
                draftUsenetIndex = reordered.indexOf(BUILT_IN_USENET_KEY).takeIf { it >= 0 }
            )
        }
        return toIndex
    }

    fun confirmAddonMove() {
        val draft = addonDraftOrder ?: return
        val baseline = addonMoveBaseline ?: return
        val draftUsenetIndex = draft.indexOf(BUILT_IN_USENET_KEY)
        val addonsAbove = draft.take(draftUsenetIndex.coerceAtLeast(0))
        val baselineAbove = baseline.take(baseline.indexOf(BUILT_IN_USENET_KEY).coerceAtLeast(0))
        val usenetMoved = draftUsenetIndex >= 0 && addonsAbove.toSet() != baselineAbove.toSet()
        val originalAddonsAbove = _uiState.value.builtInUsenet?.addonsAbove
        val usenetProfileId = if (usenetMoved) profileManager.activeProfileId.value else null
        if (usenetProfileId != null && !updateBuiltInUsenet(usenetProfileId) { it.copy(addonsAbove = addonsAbove) }) {
            cancelAddonMove()
            return
        }
        clearAddonMove()

        val addonUrls = draft.filterNot { it == BUILT_IN_USENET_KEY }
        if (addonUrls == baseline.filterNot { it == BUILT_IN_USENET_KEY }) return

        val generation = ++addonPersistGeneration
        pendingAddonOrder = addonUrls
        viewModelScope.launch {
            var wrote = false
            try {
                withContext(NonCancellable) {
                    addonRepository.setAddonOrder(addonUrls)
                    wrote = true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                wrote = false
            }
            if (!wrote && generation == addonPersistGeneration) {
                if (pendingAddonOrder == addonUrls) {
                    pendingAddonOrder = null
                }
                if (_uiState.value.movingAddonKey == null) {
                    if (usenetProfileId != null) {
                        updateBuiltInUsenet(usenetProfileId) {
                            if (it.addonsAbove == addonsAbove) it.copy(addonsAbove = originalAddonsAbove) else it
                        }
                    }
                    _uiState.update { it.copy(installedAddons = orderAddonsByKeys(it.installedAddons, baseline)) }
                }
            }
        }
        viewModelScope.launch {
            delay(2_500L)
            if (generation == addonPersistGeneration && pendingAddonOrder == addonUrls) {
                pendingAddonOrder = null
            }
        }
    }

    fun cancelAddonMove() {
        val baseline = addonMoveBaseline ?: return
        pendingAddonOrder = null
        clearAddonMove(baseline)
    }

    private fun clearAddonMove(restoreOrder: List<String>? = null) {
        addonDraftOrder = null
        addonMoveBaseline = null
        _uiState.update { state ->
            state.copy(
                movingAddonKey = null,
                draftUsenetIndex = null,
                installedAddons = restoreOrder?.let { orderAddonsByKeys(state.installedAddons, it) } ?: state.installedAddons
            )
        }
    }

    private fun orderAddonsByKeys(
        addons: List<Addon>,
        orderKeys: List<String>
    ): List<Addon> {
        val byUrl = addons.associateBy { it.baseUrl }
        val seen = LinkedHashSet<String>()
        val ordered = ArrayList<Addon>(addons.size)
        for (url in orderKeys) {
            val addon = byUrl[url] ?: continue
            if (seen.add(url)) ordered.add(addon)
        }
        for (addon in addons) {
            if (seen.add(addon.baseUrl)) ordered.add(addon)
        }
        return ordered
    }

    fun startQrMode(webConfigMode: AddonWebConfigMode = this.webConfigMode) {
        val ip = DeviceIpAddress.get(context)
        if (ip == null) {
            _uiState.update { it.copy(error = context.getString(R.string.error_network_required)) }
            return
        }

        stopServerInternal()

        server = AddonConfigServer.startOnAvailablePort(
            context = context,
            webConfigMode = webConfigMode,
            currentPageStateProvider = {
                val addons = _uiState.value.installedAddons
                val orderedCatalogs = buildOrderedCatalogEntries(
                    addons = addons.enabledAddons(),
                    savedOrderKeys = homeCatalogOrderKeys,
                    disabledKeys = disabledHomeCatalogKeys
                )
                // Build unified catalog list with collections interleaved
                val catalogInfos = orderedCatalogs.map { catalog ->
                    CatalogInfo(
                        key = catalog.key,
                        disableKey = catalog.disableKey,
                        catalogName = catalog.catalogName,
                        addonName = catalog.addonName,
                        type = catalog.typeLabel,
                        isDisabled = catalog.isDisabled
                    )
                }
                val collectionInfos = currentCollections.map { col ->
                    val colKey = "collection_${col.id}"
                    CatalogInfo(
                        key = colKey,
                        disableKey = colKey,
                        catalogName = col.title,
                        addonName = "${col.folders.size} folder${if (col.folders.size != 1) "s" else ""}",
                        type = "collection",
                        isDisabled = colKey in disabledHomeCatalogKeys
                    )
                }

                val unifiedCatalogs: List<CatalogInfo>
                if (followAddonsOrderEnabled) {
                    // In follow mode: addon catalogs in manifest order, collections placed by saved position
                    val addonKeys = catalogInfos.map { it.key }
                    val collectionKeysSet = collectionInfos.map { it.key }.toSet()
                    val catalogByKey = (catalogInfos + collectionInfos).associateBy { it.key }
                    val savedValid = homeCatalogOrderKeys.filter { it in catalogByKey }.distinct()

                    if (savedValid.isNotEmpty()) {
                        val result = mutableListOf<String>()
                        var addonPointer = 0
                        for (savedKey in savedValid) {
                            if (savedKey in collectionKeysSet) {
                                result.add(savedKey)
                            } else {
                                val targetIdx = addonKeys.indexOf(savedKey)
                                if (targetIdx >= 0) {
                                    while (addonPointer <= targetIdx) {
                                        val ak = addonKeys[addonPointer]
                                        if (ak !in result) result.add(ak)
                                        addonPointer++
                                    }
                                }
                            }
                        }
                        while (addonPointer < addonKeys.size) {
                            val ak = addonKeys[addonPointer]
                            if (ak !in result) result.add(ak)
                            addonPointer++
                        }
                        for (ck in collectionKeysSet) {
                            if (ck !in result) result.add(ck)
                        }
                        unifiedCatalogs = result.mapNotNull { catalogByKey[it] }
                    } else {
                        unifiedCatalogs = catalogInfos + collectionInfos
                    }
                } else {
                    // Interleave based on saved order
                    val catalogByKey = (catalogInfos + collectionInfos).associateBy { it.key }
                    val savedOrder = homeCatalogOrderKeys
                    val orderedKeys = savedOrder.filter { it in catalogByKey }
                    val unseenKeys = catalogByKey.keys - orderedKeys.toSet()
                    unifiedCatalogs = (orderedKeys + unseenKeys).mapNotNull { catalogByKey[it] }
                }

                PageState(
                    addons = addons.map { addon ->
                        AddonInfo(
                            url = addon.baseUrl,
                            name = addon.displayName.ifBlank { addon.baseUrl },
                            description = addon.description
                        )
                    },
                    catalogs = unifiedCatalogs,
                    collections = collectionsToServerFormat(currentCollections),
                    disabledCollectionKeys = disabledHomeCatalogKeys
                        .filter { it.startsWith("collection_") },
                    followAddonsOrder = followAddonsOrderEnabled
                )
            },
            onChangeProposed = { change -> handleChangeProposed(change) },
            tmdbMetadataProvider = { request -> fetchTmdbSourceMetadata(request) },
            tmdbSearchProvider = { request -> searchTmdbSources(request) },
            traktMetadataProvider = { request -> fetchTraktSourceMetadata(request) },
            traktSearchProvider = { request -> searchTraktSources(request) },
            logoProvider = { logoBytes }
        )

        val activeServer = server
        if (activeServer == null) {
            _uiState.update { it.copy(error = context.getString(R.string.error_server_ports_unavailable)) }
            return
        }

        val url = "http://$ip:${activeServer.listeningPort}"
        val qrBitmap = QrCodeGenerator.generate(url, 512)

        _uiState.update {
            it.copy(
                isQrModeActive = true,
                qrCodeBitmap = qrBitmap,
                serverUrl = url,
                error = null
            )
        }
    }

    fun stopQrMode() {
        stopServerInternal()
        _uiState.update {
            it.copy(
                isQrModeActive = false,
                qrCodeBitmap = null,
                serverUrl = null,
                pendingChange = null
            )
        }
    }

    private fun stopServerInternal() {
        server?.stop()
        server = null
    }

    private fun fetchTmdbSourceMetadata(request: TmdbSourceMetadataRequest): TmdbSourceMetadataInfo? {
        val sourceType = runCatching { TmdbCollectionSourceType.valueOf(request.sourceType.uppercase()) }.getOrNull()
            ?: return null
        return runBlocking {
            runCatching {
                val metadata = when (sourceType) {
                    TmdbCollectionSourceType.LIST -> tmdbCollectionSourceResolver.listImportMetadata(request.tmdbId)
                    TmdbCollectionSourceType.COLLECTION -> tmdbCollectionSourceResolver.collectionImportMetadata(request.tmdbId)
                    TmdbCollectionSourceType.COMPANY -> tmdbCollectionSourceResolver.companyImportMetadata(request.tmdbId)
                    TmdbCollectionSourceType.NETWORK -> tmdbCollectionSourceResolver.networkImportMetadata(request.tmdbId)
                    TmdbCollectionSourceType.PERSON,
                    TmdbCollectionSourceType.DIRECTOR -> tmdbCollectionSourceResolver.personImportMetadata(request.tmdbId)
                    TmdbCollectionSourceType.DISCOVER -> return@runBlocking null
                }
                TmdbSourceMetadataInfo(
                    title = metadata.title,
                    coverImageUrl = metadata.coverImageUrl
                )
            }.getOrNull()
        }
    }

    private fun searchTmdbSources(request: TmdbSourceSearchRequest): List<TmdbSourceSearchResultInfo> {
        val sourceType = runCatching { TmdbCollectionSourceType.valueOf(request.sourceType.uppercase()) }.getOrNull()
            ?: return emptyList()
        return runBlocking {
            runCatching {
                when (sourceType) {
                    TmdbCollectionSourceType.COMPANY -> tmdbCollectionSourceResolver.searchCompanies(request.query)
                        .map {
                            TmdbSourceSearchResultInfo(
                                id = it.id,
                                title = it.name ?: context.getString(com.nuvio.tv.R.string.web_tmdb_company_fallback, it.id),
                                subtitle = it.originCountry?.takeIf { value -> value.isNotBlank() }
                            )
                        }
                    TmdbCollectionSourceType.COLLECTION -> tmdbCollectionSourceResolver.searchCollections(request.query)
                        .map {
                            TmdbSourceSearchResultInfo(
                                id = it.id,
                                title = it.name ?: context.getString(com.nuvio.tv.R.string.web_tmdb_collection_fallback, it.id),
                                subtitle = it.overview?.takeIf { value -> value.isNotBlank() }
                            )
                        }
                    else -> emptyList()
                }
            }.getOrElse { emptyList() }
        }
    }

    private fun fetchTraktSourceMetadata(request: TraktSourceMetadataRequest): TraktSourceMetadataInfo? {
        return runBlocking {
            runCatching {
                val metadata = traktPublicListSourceResolver.listImportMetadata(request.input)
                TraktSourceMetadataInfo(
                    title = metadata.title,
                    coverImageUrl = metadata.coverImageUrl,
                    traktListId = metadata.traktListId
                )
            }.getOrNull()
        }
    }

    private fun searchTraktSources(request: TraktSourceSearchRequest): List<TraktSourceSearchResultInfo> {
        return runBlocking {
            runCatching {
                traktPublicListSourceResolver.searchPublicLists(request.query).map {
                    TraktSourceSearchResultInfo(
                        id = it.traktListId,
                        title = it.title,
                        subtitle = it.subtitle,
                        coverImageUrl = it.coverImageUrl
                    )
                }
            }.getOrElse { emptyList() }
        }
    }

    private fun handleChangeProposed(change: PendingAddonChange) {
        val currentUrls = _uiState.value.installedAddons.map { normalizeUrlForComparison(it.baseUrl) }.toSet()
        val proposedNormalized = change.proposedUrls.map { normalizeUrlForComparison(it) }.toSet()
        val currentCatalogEntries = buildOrderedCatalogEntries(
            addons = _uiState.value.installedAddons.enabledAddons(),
            savedOrderKeys = homeCatalogOrderKeys,
            disabledKeys = disabledHomeCatalogKeys
        )
        val availableCatalogKeys = currentCatalogEntries.map { it.key }.toSet()
        val collectionKeysSet = currentCollections.map { "collection_${it.id}" }.toSet()
        val allValidOrderKeys = availableCatalogKeys + collectionKeysSet
        val availableDisableKeyToName = currentCatalogEntries.associate { entry ->
            entry.disableKey to "${entry.catalogName} • ${entry.addonName}"
        }

        val added = change.proposedUrls.filter { normalizeUrlForComparison(it) !in currentUrls }
        val removed = _uiState.value.installedAddons
            .map { it.baseUrl }
            .filter { normalizeUrlForComparison(it) !in proposedNormalized }
        val resolvedProposedCatalogOrderKeys = if (change.proposedCatalogOrderKeys.isEmpty()) {
            currentCatalogEntries.map { it.key }
        } else {
            change.proposedCatalogOrderKeys
                .asSequence()
                .filter { it in allValidOrderKeys }
                .distinct()
                .toList()
        }
        val currentDisabledCatalogKeys = currentCatalogEntries
            .filter { it.isDisabled }
            .map { it.disableKey }
            .toSet()
        val resolvedProposedDisabledCatalogKeys = if (change.proposedDisabledCatalogKeys.isEmpty()) {
            currentDisabledCatalogKeys.toList()
        } else {
            change.proposedDisabledCatalogKeys
                .asSequence()
                .filter { it in availableDisableKeyToName }
                .distinct()
                .toList()
        }
        val proposedDisabledSet = resolvedProposedDisabledCatalogKeys.toSet()
        val newlyDisabledCatalogs = (proposedDisabledSet - currentDisabledCatalogKeys)
            .mapNotNull { availableDisableKeyToName[it] }
        val newlyEnabledCatalogs = (currentDisabledCatalogKeys - proposedDisabledSet)
            .mapNotNull { availableDisableKeyToName[it] }
        val catalogsReordered = resolvedProposedCatalogOrderKeys != currentCatalogEntries.map { it.key }

        val removedNameMap = _uiState.value.installedAddons
            .associateBy({ normalizeUrlForComparison(it.baseUrl) }, { it.displayName })
        val removedNames = removed.associateWith { url ->
            removedNameMap[normalizeUrlForComparison(url)] ?: url
        }

        val proposedCollectionsJson = change.proposedCollectionsJson
        val collectionsChanged = proposedCollectionsJson != null
        val proposedCollectionCount = if (proposedCollectionsJson != null) {
            try { parseCollectionsFromJson(proposedCollectionsJson).size } catch (_: Exception) { 0 }
        } else 0
        val proposedDisabledCollectionKeys = change.proposedDisabledCollectionKeys

        _uiState.update {
            it.copy(
                pendingChange = PendingChangeInfo(
                    changeId = change.id,
                    proposedUrls = change.proposedUrls,
                    proposedCatalogOrderKeys = resolvedProposedCatalogOrderKeys,
                    proposedDisabledCatalogKeys = resolvedProposedDisabledCatalogKeys,
                    addedUrls = added,
                    removedUrls = removed,
                    catalogsReordered = catalogsReordered,
                    disabledCatalogNames = newlyDisabledCatalogs,
                    enabledCatalogNames = newlyEnabledCatalogs,
                    removedNames = removedNames,
                    collectionsChanged = collectionsChanged,
                    proposedCollectionsJson = proposedCollectionsJson,
                    proposedCollectionCount = proposedCollectionCount,
                    proposedDisabledCollectionKeys = proposedDisabledCollectionKeys,
                    proposedFollowAddonsOrder = change.proposedFollowAddonsOrder,
                    trackingConsentUrls = change.trackingConsentUrls
                )
            )
        }

        addedAddonsFetch = null
        if (added.isNotEmpty()) {
            val fetch = viewModelScope.async { fetchAddedAddons(added) }
            addedAddonsFetch = change.id to fetch
            viewModelScope.launch {
                val addedAddons = fetch.await()
                val addedNames = addedAddons.mapValues { (url, addon) ->
                    addon?.name?.ifBlank { url } ?: url
                }
                _uiState.update { state ->
                    val pending = state.pendingChange
                    if (pending == null || pending.changeId != change.id) {
                        state
                    } else {
                        state.copy(pendingChange = pending.copy(addedNames = addedNames))
                    }
                }
            }
        }
    }

    private suspend fun fetchAddedAddons(urls: List<String>): Map<String, Addon?> =
        withContext(Dispatchers.IO) {
            urls.map { url ->
                async {
                    val result = runCatching {
                        withTimeoutOrNull(15_000L) { addonRepository.fetchAddon(url) }
                    }.getOrNull()
                    url to (result as? NetworkResult.Success)?.data
                }
            }.awaitAll().toMap()
        }

    private suspend fun resolveTrackingConsentNames(changeId: String, urls: List<String>): List<String> {
        val initial = addedAddonsFetch
            ?.takeIf { (fetchChangeId, _) -> fetchChangeId == changeId }
            ?.second
            ?.await()
            ?: fetchAddedAddons(urls)
        val failedUrls = urls.filter { initial[it] == null }
        val retried = if (failedUrls.isEmpty()) emptyMap() else fetchAddedAddons(failedUrls)
        return urls.mapNotNull { url ->
            val addon = initial[url] ?: retried[url]
            when {
                addon == null -> url
                addon.isTrackingAddon -> addon.name.ifBlank { url }
                else -> null
            }
        }
    }

    private fun isCurrentPendingChange(changeId: String): Boolean =
        _uiState.value.pendingChange?.changeId == changeId

    fun dismissPendingTrackingConsent() {
        _uiState.update { state ->
            state.copy(pendingChange = state.pendingChange?.copy(awaitingTrackingConsent = false))
        }
    }

    fun confirmPendingChange(trackingConsentGiven: Boolean = false) {
        val pending = _uiState.value.pendingChange ?: return

        _uiState.update { it.copy(pendingChange = pending.copy(isApplying = true, awaitingTrackingConsent = false)) }

        viewModelScope.launch {
            if (!trackingConsentGiven && pending.addedUrls.isNotEmpty()) {
                val consentedUrls = pending.trackingConsentUrls.map { normalizeUrlForComparison(it) }.toSet()
                val urlsNeedingConsent = pending.addedUrls.filter { normalizeUrlForComparison(it) !in consentedUrls }
                val trackingNames = if (urlsNeedingConsent.isEmpty()) {
                    emptyList()
                } else {
                    resolveTrackingConsentNames(pending.changeId, urlsNeedingConsent)
                }
                if (!isCurrentPendingChange(pending.changeId)) return@launch
                if (trackingNames.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            pendingChange = state.pendingChange?.copy(
                                isApplying = false,
                                trackingAddonNames = trackingNames,
                                awaitingTrackingConsent = true
                            )
                        )
                    }
                    return@launch
                }
            }
            if (!isCurrentPendingChange(pending.changeId)) return@launch
            addonRepository.setAddonOrder(pending.proposedUrls)
            applyCatalogPreferencesFromPending(pending, pending.proposedUrls)
            if (pending.collectionsChanged && pending.proposedCollectionsJson != null) {
                try {
                    val newCollections = parseCollectionsFromJson(pending.proposedCollectionsJson)
                    collectionsDataStore.setCollections(newCollections)
                    collectionSyncService.triggerPush()
                } catch (_: Exception) { }
            }
            // Apply disabled collection key changes
            if (pending.proposedDisabledCollectionKeys.isNotEmpty() || disabledHomeCatalogKeys.any { it.startsWith("collection_") }) {
                val nonCollectionDisabledKeys = disabledHomeCatalogKeys.filter { !it.startsWith("collection_") }
                val mergedDisabledKeys = nonCollectionDisabledKeys + pending.proposedDisabledCollectionKeys
                layoutPreferenceDataStore.setDisabledHomeCatalogKeys(mergedDisabledKeys)
                homeCatalogSettingsSyncService.triggerPush()
            }
            // Apply follow addons order change
            if (pending.proposedFollowAddonsOrder != null) {
                layoutPreferenceDataStore.setFollowAddonsOrder(pending.proposedFollowAddonsOrder)
            }
            server?.confirmChange(pending.changeId)

            _uiState.update { it.copy(pendingChange = null) }

            delay(2500)

            stopServerInternal()
            _uiState.update {
                it.copy(
                    isQrModeActive = false,
                    qrCodeBitmap = null,
                    serverUrl = null
                )
            }
        }
    }

    fun rejectPendingChange() {
        val pending = _uiState.value.pendingChange ?: return
        server?.rejectChange(pending.changeId)
        _uiState.update { it.copy(pendingChange = null) }
    }

    private suspend fun applyCatalogPreferencesFromPending(
        pending: PendingChangeInfo,
        validUrls: List<String>
    ) {
        val validUrlSet = validUrls.map { normalizeUrlForComparison(it) }.toSet()
        val targetAddons = _uiState.value.installedAddons.filter { addon ->
            addon.enabled && normalizeUrlForComparison(addon.baseUrl) in validUrlSet
        }
        val availableCatalogEntries = buildOrderedCatalogEntries(
            addons = targetAddons,
            savedOrderKeys = homeCatalogOrderKeys,
            disabledKeys = disabledHomeCatalogKeys
        )
        val availableCatalogKeys = availableCatalogEntries.map { it.key }.toSet()
        val availableDisableKeys = availableCatalogEntries.map { it.disableKey }.toSet()
        // Collection keys are also valid in the ordering
        val collectionKeys = currentCollections.map { "collection_${it.id}" }.toSet()
        val allValidOrderKeys = availableCatalogKeys + collectionKeys

        val validCatalogOrder = pending.proposedCatalogOrderKeys
            .asSequence()
            .filter { it in allValidOrderKeys }
            .distinct()
            .toList()
        val validDisabledCatalogs = pending.proposedDisabledCatalogKeys
            .asSequence()
            .filter { it in availableDisableKeys }
            .distinct()
            .toList()

        layoutPreferenceDataStore.setHomeCatalogOrderKeys(validCatalogOrder)
        layoutPreferenceDataStore.setDisabledHomeCatalogKeys(validDisabledCatalogs)
        homeCatalogSettingsSyncService.triggerPush()
    }

    private fun observeCatalogPreferences() {
        viewModelScope.launch {
            layoutPreferenceDataStore.homeCatalogOrderKeys.collect { keys ->
                homeCatalogOrderKeys = keys
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.disabledHomeCatalogKeys.collect { keys ->
                disabledHomeCatalogKeys = keys.toSet()
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.followAddonsOrder.collect { enabled ->
                followAddonsOrderEnabled = enabled
            }
        }
    }

    private fun observeCollections() {
        viewModelScope.launch {
            collectionsDataStore.collections.collect { cols ->
                currentCollections = cols
            }
        }
    }

    private fun collectionsToServerFormat(cols: List<Collection>): List<CollectionInfo> {
        return cols.map { col ->
            CollectionInfo(
                id = col.id,
                title = col.title,
                backdropImageUrl = col.backdropImageUrl,
                pinToTop = col.pinToTop,
                focusGlowEnabled = col.focusGlowEnabled,
                viewMode = col.viewMode.name,
                showAllTab = col.showAllTab,
                folders = col.folders.map { folder ->
                    FolderInfo(
                        id = folder.id,
                        title = folder.title,
                        coverImageUrl = folder.coverImageUrl,
                        focusGifUrl = folder.focusGifUrl,
                        focusGifEnabled = folder.focusGifEnabled,
                        coverEmoji = folder.coverEmoji,
                        tileShape = folder.tileShape.name,
                        hideTitle = folder.hideTitle,
                        heroBackdropUrl = folder.heroBackdropUrl,
                        heroVideoUrl = folder.heroVideoUrl,
                        titleLogoUrl = folder.titleLogoUrl,
                        catalogSources = folder.catalogSources.map { src ->
                            CatalogSourceInfo(
                                addonId = src.addonId,
                                type = src.type,
                                catalogId = src.catalogId,
                                genre = src.genre
                            )
                        },
                        sources = folder.sources.map { source ->
                            when (source) {
                                is AddonCatalogCollectionSource -> CollectionSourceInfo(
                                    provider = "addon",
                                    addonId = source.addonId,
                                    type = source.type,
                                    catalogId = source.catalogId,
                                    genre = source.genre
                                )
                                is TmdbCollectionSource -> CollectionSourceInfo(
                                    provider = "tmdb",
                                    tmdbSourceType = source.sourceType.name,
                                    title = source.title,
                                    tmdbId = source.tmdbId,
                                    mediaType = source.mediaType.name,
                                    sortBy = source.sortBy,
                                    filters = TmdbFiltersInfo(
                                        withGenres = source.filters.withGenres,
                                        releaseDateGte = source.filters.releaseDateGte,
                                        releaseDateLte = source.filters.releaseDateLte,
                                        voteAverageGte = source.filters.voteAverageGte,
                                        voteAverageLte = source.filters.voteAverageLte,
                                        voteCountGte = source.filters.voteCountGte,
                                        withOriginalLanguage = source.filters.withOriginalLanguage,
                                        withOriginCountry = source.filters.withOriginCountry,
                                        withKeywords = source.filters.withKeywords,
                                        withCompanies = source.filters.withCompanies,
                                        withNetworks = source.filters.withNetworks,
                                        year = source.filters.year,
                                        watchRegion = source.filters.watchRegion,
                                        withWatchProviders = source.filters.withWatchProviders
                                    )
                                )
                                is TraktCollectionSource -> CollectionSourceInfo(
                                    provider = "trakt",
                                    title = source.title,
                                    traktListId = source.traktListId,
                                    mediaType = source.mediaType.name,
                                    sortBy = source.sortBy,
                                    sortHow = source.sortHow
                                )
                            }
                        }
                    )
                }
            )
        }
    }

    private fun parseCollectionsFromJson(json: String): List<Collection> {
        return collectionsDataStore.importFromJson(json)
    }

    private fun observeInstalledAddons() {
        viewModelScope.launch {
            if (_uiState.value.installedAddons.isEmpty()) {
                _uiState.update { it.copy(isLoading = true) }
            }
            addonRepository.getInstalledAddons()
                .catch { error ->
                    _uiState.update { it.copy(isLoading = false, error = error.message) }
                }
                .collect { addons ->
                    val draftAddonUrls = addonDraftOrder?.filterNot { it == BUILT_IN_USENET_KEY }
                    if (draftAddonUrls != null && draftAddonUrls.toSet() != addons.mapTo(mutableSetOf()) { it.baseUrl }) {
                        cancelAddonMove()
                    }
                    val draft = addonDraftOrder
                    val pending = pendingAddonOrder
                    val ordered = when {
                        draft != null -> orderAddonsByKeys(addons, draft)
                        pending != null -> {
                            val emittedKeys = addons.map { it.baseUrl }
                            if (emittedKeys == pending || emittedKeys.toSet() != pending.toSet()) {
                                pendingAddonOrder = null
                                addons
                            } else {
                                orderAddonsByKeys(addons, pending)
                            }
                        }
                        else -> addons
                    }
                    _uiState.update { state ->
                        state.copy(
                            installedAddons = ordered,
                            isLoading = false,
                            error = null
                        )
                    }
                }
        }
    }

    private fun observeBuiltInUsenet() {
        viewModelScope.launch {
            usenetSourceSettings.snapshots.flowOn(Dispatchers.IO).collectLatest { (_, result) ->
                val row = result.getOrNull()?.toBuiltInUsenetRow()
                if ((row == null) != (_uiState.value.builtInUsenet == null)) cancelAddonMove()
                _uiState.update { it.copy(builtInUsenet = row) }
            }
        }
    }

    private fun UsenetSourceConfiguration.toBuiltInUsenetRow(): BuiltInUsenetRow? =
        if (configured) BuiltInUsenetRow(enabled, addonsAbove, firstUseAccepted, customAddonName) else null

    override fun onCleared() {
        super.onCleared()
        stopServerInternal()
    }

    private fun buildOrderedCatalogEntries(
        addons: List<Addon>,
        savedOrderKeys: List<String>,
        disabledKeys: Set<String>
    ): List<QrCatalogEntry> {
        val defaultEntries = buildDefaultCatalogEntries(addons)
        val entryByKey = defaultEntries.associateBy { it.key }
        val defaultOrderKeys = defaultEntries.map { it.key }
        val savedValid = savedOrderKeys
            .asSequence()
            .filter { it in entryByKey }
            .distinct()
            .toList()
        val savedSet = savedValid.toSet()
        val effectiveOrder = savedValid + defaultOrderKeys.filterNot { it in savedSet }

        return effectiveOrder.mapNotNull { key ->
            val entry = entryByKey[key] ?: return@mapNotNull null
            entry.copy(
                isDisabled = entry.disableKey in disabledKeys ||
                    (entry.legacyDisableKey != null && entry.legacyDisableKey in disabledKeys)
            )
        }
    }

    private fun buildDefaultCatalogEntries(addons: List<Addon>): List<QrCatalogEntry> {
        val entries = mutableListOf<QrCatalogEntry>()
        val seenKeys = mutableSetOf<String>()

        addons.enabledAddons().forEach { addon ->
            addon.catalogs
                .filterNot { it.isSearchOnlyCatalog() }
                .forEach { catalog ->
                    val key = catalogKey(
                        addonId = addon.id,
                        type = catalog.apiType,
                        catalogId = catalog.id
                    )
                    if (seenKeys.add(key)) {
                        entries.add(
                            QrCatalogEntry(
                                key = key,
                                disableKey = homeCatalogKey(
                                    addonId = addon.id,
                                    type = catalog.apiType,
                                    catalogId = catalog.id
                                ),
                                legacyDisableKey = homeLegacyDisabledCatalogKey(
                                    addonBaseUrl = addon.baseUrl,
                                    type = catalog.apiType,
                                    catalogId = catalog.id,
                                    catalogName = catalog.name
                                ),
                                catalogName = catalog.name,
                                addonName = addon.displayName,
                                typeLabel = catalog.apiType
                            )
                        )
                    }
                }
        }
        return entries
    }

    private fun catalogKey(addonId: String, type: String, catalogId: String): String {
        return homeCatalogKey(addonId, type, catalogId)
    }

    private data class QrCatalogEntry(
        val key: String,
        val disableKey: String,
        val legacyDisableKey: String? = null,
        val catalogName: String,
        val addonName: String,
        val typeLabel: String,
        val isDisabled: Boolean = false
    )
}
