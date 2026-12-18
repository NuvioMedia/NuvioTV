package com.nuvio.tv.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.network.IPv4FirstDns
import com.nuvio.tv.core.runtime.AppRestarter
import com.nuvio.tv.data.local.DeviceLocalPlayerPreferences
import com.nuvio.tv.data.local.ImagePerformancePreferences
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.NetworkPreferences
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.SentrySettingsDataStore
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.ui.screens.player.NuvioExoPlayerPerformanceHelper
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Named
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.OkHttpClient

data class AdvancedSettingsUiState(
    val fastHorizontalNavigationEnabled: Boolean = false,
    val smoothBringIntoViewEnabled: Boolean = true,
    val composeHighlighterEnabled: Boolean = false,
    val playbackIssueReportsEnabled: Boolean = false,
    val playerStatsHudEnabled: Boolean = false,
    val rgb565Enabled: Boolean = true,
    val hardwareBitmapsEnabled: Boolean = false,
    val ipv4Only: Boolean = false,
    val sentryEnabled: Boolean = true,
    val usenet: com.nuvio.tv.core.usenet.UsenetConfiguration = com.nuvio.tv.core.usenet.UsenetConfiguration()
)

sealed class AdvancedSettingsEvent {
    data class SetUsenet(val configuration: com.nuvio.tv.core.usenet.UsenetConfiguration) : AdvancedSettingsEvent()
    data class SetFastHorizontalNavigationEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetSmoothBringIntoViewEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetComposeHighlighterEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetPlaybackIssueReportsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetPlayerStatsHudEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetRgb565Enabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetHardwareBitmapsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetIpv4Only(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetSentryEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
}

@HiltViewModel
class AdvancedSettingsViewModel @Inject constructor(
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val sentrySettingsDataStore: SentrySettingsDataStore,
    private val imagePerformancePreferences: ImagePerformancePreferences,
    private val networkPreferences: NetworkPreferences,
    private val streamRepository: StreamRepository,
    private val directDebridResolver: DirectDebridResolver,
    @param:Named("addonPermissive") private val addonHttpClient: OkHttpClient,
    @param:Named("directDebrid") private val directDebridHttpClient: OkHttpClient,
    private val appRestarter: AppRestarter,
    private val usenetSettings: com.nuvio.tv.core.usenet.UsenetSettings,
    @param:ApplicationContext private val appContext: Context
) : ViewModel() {
    private val ipv4OnlyMutex = Mutex()
    private val _uiState = MutableStateFlow(AdvancedSettingsUiState())
    val uiState: StateFlow<AdvancedSettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            usenetSettings.settings.collectLatest { configuration -> _uiState.update { it.copy(usenet = configuration) } }
        }
        _uiState.update {
            it.copy(
                rgb565Enabled = imagePerformancePreferences.rgb565Enabled,
                hardwareBitmapsEnabled = imagePerformancePreferences.hardwareBitmapsEnabled,
                ipv4Only = networkPreferences.ipv4Only
            )
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.fastHorizontalNavigationEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(fastHorizontalNavigationEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.smoothBringIntoViewEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(smoothBringIntoViewEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.composeHighlighterEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(composeHighlighterEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            playerSettingsDataStore.playerSettings.collectLatest { settings ->
                _uiState.update { it.copy(playbackIssueReportsEnabled = settings.playbackIssueReportsEnabled) }
            }
        }
        viewModelScope.launch {
            deviceLocalPlayerPreferences.playerStatsHudEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(playerStatsHudEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            sentrySettingsDataStore.enabled.collectLatest { enabled ->
                _uiState.update { it.copy(sentryEnabled = enabled) }
            }
        }
    }

    fun onEvent(event: AdvancedSettingsEvent) {
        when (event) {
            is AdvancedSettingsEvent.SetUsenet -> usenetSettings.update(event.configuration)
            is AdvancedSettingsEvent.SetFastHorizontalNavigationEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setFastHorizontalNavigationEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetSmoothBringIntoViewEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setSmoothBringIntoViewEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetComposeHighlighterEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setComposeHighlighterEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetPlaybackIssueReportsEnabled -> {
                viewModelScope.launch {
                    playerSettingsDataStore.setPlaybackIssueReportsEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetPlayerStatsHudEnabled -> {
                viewModelScope.launch {
                    deviceLocalPlayerPreferences.setPlayerStatsHudEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetRgb565Enabled -> {
                if (imagePerformancePreferences.setRgb565Enabled(event.enabled)) {
                    _uiState.update { it.copy(rgb565Enabled = event.enabled) }
                    appRestarter.restart()
                }
            }
            is AdvancedSettingsEvent.SetHardwareBitmapsEnabled -> {
                if (imagePerformancePreferences.setHardwareBitmapsEnabled(event.enabled)) {
                    _uiState.update { it.copy(hardwareBitmapsEnabled = event.enabled) }
                    SingletonImageLoader.get(appContext).memoryCache?.clear()
                }
            }
            is AdvancedSettingsEvent.SetIpv4Only -> {
                viewModelScope.launch { setIpv4Only(event.enabled) }
            }
            is AdvancedSettingsEvent.SetSentryEnabled -> {
                viewModelScope.launch {
                    sentrySettingsDataStore.setEnabled(event.enabled)
                }
            }
        }
    }

    /**
     * Applies the address family at once, without restarting the app. Idle connections opened
     * over the other family are closed and stream links fetched over it are dropped, because
     * some servers tie their links to the address that requested them.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    internal suspend fun setIpv4Only(enabled: Boolean) {
        // Closing a TLS connection can write to the socket, which Android forbids on the main thread.
        // NonCancellable keeps a quick Back press from leaving preference, DNS flag and caches out of sync.
        withContext(Dispatchers.IO + NonCancellable) {
            ipv4OnlyMutex.withLock {
                if (!networkPreferences.setIpv4Only(enabled)) return@withLock
                IPv4FirstDns.ipv4Only = enabled
                _uiState.update { it.copy(ipv4Only = enabled) }
                // The addon client shares its pool with the first-party client it is built from.
                addonHttpClient.connectionPool.evictAll()
                directDebridHttpClient.connectionPool.evictAll()
                NuvioExoPlayerPerformanceHelper.sharedConnectionPool.evictAll()
                removeCachedStreamResponses(addonHttpClient.cache)
                streamRepository.clearCachedStreams()
                directDebridResolver.clear()
            }
        }
    }
}

internal fun removeCachedStreamResponses(cache: Cache?) {
    val urls = runCatching { cache?.urls() }.getOrNull() ?: return
    while (runCatching { urls.hasNext() }.getOrDefault(false)) {
        val url = runCatching { urls.next() }.getOrNull() ?: break
        if (url.contains("/stream/")) {
            runCatching { urls.remove() }
        }
    }
}
