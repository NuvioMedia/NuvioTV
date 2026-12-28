package com.nuvio.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingRatings
import com.nuvio.tv.core.usenet.UsenetSettings
import com.nuvio.tv.data.local.AmbientModeDataStore
import com.nuvio.tv.data.local.AnimeSkipSettingsDataStore
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.SettingsSearchHistoryDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.ThemeDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.mdblist.MdbListAuthStore
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.ServerConfiguration
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

internal data class SettingsSearchDynamicState(
    val amoledMode: Boolean = false,
    val ambientModeEnabled: Boolean = false,
    val selectedHomeLayout: HomeLayout = HomeLayout.MODERN,
    val heroSectionEnabled: Boolean = true,
    val modernSidebarEnabled: Boolean = false,
    val discoverLocation: DiscoverLocation = DiscoverLocation.IN_SEARCH,
    val continueWatchingEnabled: Boolean = true,
    val useEpisodeThumbnailsInCw: Boolean = true,
    val focusedPosterBackdropExpandEnabled: Boolean = true,
    val focusedPosterBackdropTrailerEnabled: Boolean = false,
    val modernLandscapePostersEnabled: Boolean = false,
    val cardDepthEnabled: Boolean = false,
    val customPosterActive: Boolean = false,
    val detailPageTrailerAutoplayEnabled: Boolean = true,
    val detailPageTrailerPlayInBackground: Boolean = false,
    val streamBadgeShowInPlayer: Boolean = false,
    val streamBadgeHasImport: Boolean = false,
    val playerSettings: PlayerSettings = PlayerSettings(),
    val p2pEnabled: Boolean = false,
    val debridHasResolverProvider: Boolean = false,
    val debridEnabled: Boolean = false,
    val debridHasMultipleResolvers: Boolean = false,
    val debridInstantPlaybackLimit: Int = 0,
    val usenetHoleFilling: Boolean = false,
    val tmdbEnabled: Boolean = false,
    val mdbListEnabled: Boolean = false,
    val mdbListRatingOrder: List<String> = SettingsSearchVisibility.DEFAULT_MDBLIST_RATING_ORDER,
    val animeSkipEnabled: Boolean = false,
    val traktConnected: Boolean = false,
    val simklConnected: Boolean = false,
    val mdbListConnected: Boolean = false,
    val traktWatchProgressActive: Boolean = false,
    val hasAvailableRatingSources: Boolean = false,
    val isSignedIn: Boolean = false
)

@HiltViewModel
class SettingsSearchViewModel @Inject constructor(
    playerSettingsDataStore: PlayerSettingsDataStore,
    layoutPreferenceDataStore: LayoutPreferenceDataStore,
    trailerSettingsDataStore: TrailerSettingsDataStore,
    themeDataStore: ThemeDataStore,
    ambientModeDataStore: AmbientModeDataStore,
    tmdbSettingsDataStore: TmdbSettingsDataStore,
    mdbListSettingsDataStore: MDBListSettingsDataStore,
    animeSkipSettingsDataStore: AnimeSkipSettingsDataStore,
    debridSettingsDataStore: DebridSettingsDataStore,
    streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    torrentSettings: TorrentSettings,
    usenetSettings: UsenetSettings,
    traktAuthDataStore: TraktAuthDataStore,
    simklAuthRepository: SimklAuthRepository,
    mdbListAuthStore: MdbListAuthStore,
    trackingRatings: TrackingRatings,
    traktSettingsDataStore: TraktSettingsDataStore,
    authManager: AuthManager,
    private val settingsSearchHistoryDataStore: SettingsSearchHistoryDataStore,
    private val serverConfiguration: ServerConfiguration
) : ViewModel() {

    val usesEmailPasswordLogin: Boolean
        get() = serverConfiguration.isCustom && serverConfiguration.capabilities.emailPasswordAuth

    internal val recentEntryKeys: StateFlow<List<String>> =
        settingsSearchHistoryDataStore.recentEntryKeys.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    internal fun recordOpenedEntry(entryKey: String) {
        viewModelScope.launch {
            settingsSearchHistoryDataStore.recordOpenedEntry(entryKey)
        }
    }

    internal fun clearRecentEntries() {
        viewModelScope.launch {
            settingsSearchHistoryDataStore.clearRecentEntries()
        }
    }

    private data class LayoutCoreSlice(
        val selectedHomeLayout: HomeLayout = HomeLayout.MODERN,
        val heroSectionEnabled: Boolean = true,
        val modernSidebarEnabled: Boolean = false,
        val discoverLocation: DiscoverLocation = DiscoverLocation.IN_SEARCH,
        val continueWatchingEnabled: Boolean = true
    )

    private data class LayoutCardsSlice(
        val useEpisodeThumbnailsInCw: Boolean = true,
        val focusedPosterBackdropExpandEnabled: Boolean = true,
        val focusedPosterBackdropTrailerEnabled: Boolean = false,
        val modernLandscapePostersEnabled: Boolean = false,
        val cardDepthEnabled: Boolean = false
    )

    private data class LayoutDetailSlice(
        val customPosterActive: Boolean = false,
        val detailPageTrailerAutoplayEnabled: Boolean = true,
        val detailPageTrailerPlayInBackground: Boolean = false,
        val streamBadgeShowInPlayer: Boolean = false,
        val streamBadgeHasImport: Boolean = false
    )

    private data class IntegrationsSlice(
        val debridHasResolverProvider: Boolean = false,
        val debridEnabled: Boolean = false,
        val debridHasMultipleResolvers: Boolean = false,
        val debridInstantPlaybackLimit: Int = 0,
        val usenetHoleFilling: Boolean = false,
        val tmdbEnabled: Boolean = false,
        val mdbListEnabled: Boolean = false,
        val mdbListRatingOrder: List<String> = SettingsSearchVisibility.DEFAULT_MDBLIST_RATING_ORDER,
        val animeSkipEnabled: Boolean = false
    )

    private data class AccountTrackingSlice(
        val traktConnected: Boolean = false,
        val simklConnected: Boolean = false,
        val mdbListConnected: Boolean = false,
        val traktWatchProgressActive: Boolean = false,
        val hasAvailableRatingSources: Boolean = false,
        val isSignedIn: Boolean = false
    )

    private val layoutCoreFlow = combine(
        layoutPreferenceDataStore.selectedLayout,
        layoutPreferenceDataStore.heroSectionEnabled,
        layoutPreferenceDataStore.modernSidebarEnabled,
        layoutPreferenceDataStore.discoverLocation,
        layoutPreferenceDataStore.continueWatchingEnabled
    ) { selectedLayout, heroEnabled, modernSidebar, discoverLocation, cwEnabled ->
        LayoutCoreSlice(
            selectedHomeLayout = selectedLayout,
            heroSectionEnabled = heroEnabled,
            modernSidebarEnabled = modernSidebar,
            discoverLocation = discoverLocation,
            continueWatchingEnabled = cwEnabled
        )
    }

    private val layoutCardsFlow = combine(
        layoutPreferenceDataStore.useEpisodeThumbnailsInCw,
        layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled,
        layoutPreferenceDataStore.modernLandscapePostersEnabled,
        layoutPreferenceDataStore.cardDepthStyle.map { it.enabled }
    ) { cwThumbs, expandPoster, focusedTrailer, modernLandscape, cardDepth ->
        LayoutCardsSlice(
            useEpisodeThumbnailsInCw = cwThumbs,
            focusedPosterBackdropExpandEnabled = expandPoster,
            focusedPosterBackdropTrailerEnabled = focusedTrailer,
            modernLandscapePostersEnabled = modernLandscape,
            cardDepthEnabled = cardDepth
        )
    }

    private val layoutDetailFlow = combine(
        layoutPreferenceDataStore.customPosterUrlPattern.map { it.isNotBlank() },
        trailerSettingsDataStore.settings,
        streamBadgeSettingsDataStore.settings
    ) { customPosterActive, trailerSettings, badgeSettings ->
        LayoutDetailSlice(
            customPosterActive = customPosterActive,
            detailPageTrailerAutoplayEnabled = trailerSettings.enabled,
            detailPageTrailerPlayInBackground = trailerSettings.playInBackground,
            streamBadgeShowInPlayer = badgeSettings.showInPlayer,
            streamBadgeHasImport = badgeSettings.rules.hasImport
        )
    }

    private val integrationsFlow = combine(
        debridSettingsDataStore.settings,
        usenetSettings.settings.map { it.holeFilling },
        tmdbSettingsDataStore.settings.map { it.enabled },
        mdbListSettingsDataStore.settings,
        animeSkipSettingsDataStore.enabled
    ) { debrid, usenetHoleFilling, tmdbEnabled, mdbList, animeSkipEnabled ->
        val resolvers = DebridProviders.configuredResolverServices(debrid)
        IntegrationsSlice(
            debridHasResolverProvider = resolvers.isNotEmpty(),
            debridEnabled = debrid.enabled,
            debridHasMultipleResolvers = resolvers.size > 1,
            debridInstantPlaybackLimit = debrid.instantPlaybackPreparationLimit,
            usenetHoleFilling = usenetHoleFilling,
            tmdbEnabled = tmdbEnabled,
            mdbListEnabled = mdbList.enabled,
            mdbListRatingOrder = mdbList.ratingOrder,
            animeSkipEnabled = animeSkipEnabled
        )
    }

    private val accountTrackingFlow = combine(
        traktAuthDataStore.isAuthenticated,
        simklAuthRepository.state.map { it.isAuthenticated },
        mdbListAuthStore.state.map { it.isAuthenticated },
        traktSettingsDataStore.watchProgressSource.map { it == WatchProgressSource.TRAKT },
        authManager.authState.map { it is AuthState.FullAccount }
    ) { traktConnected, simklConnected, mdbListConnected, traktProgressActive, isSignedIn ->
        val connectedSet = buildSet {
            if (traktConnected) add(TrackingProviderId.TRAKT)
            if (simklConnected) add(TrackingProviderId.SIMKL)
            if (mdbListConnected) add(TrackingProviderId.MDBLIST)
        }
        AccountTrackingSlice(
            traktConnected = traktConnected,
            simklConnected = simklConnected,
            mdbListConnected = mdbListConnected,
            traktWatchProgressActive = traktProgressActive,
            hasAvailableRatingSources = trackingRatings.availableSources(connectedSet).isNotEmpty(),
            isSignedIn = isSignedIn
        )
    }

    private val appearanceAndPlaybackFlow = combine(
        themeDataStore.amoledMode,
        ambientModeDataStore.settings.map { it.enabled },
        playerSettingsDataStore.playerSettings,
        torrentSettings.settings.map { it.p2pEnabled }
    ) { amoledMode, ambientEnabled, playerSettings, p2pEnabled ->
        AppearanceAndPlaybackSlice(
            amoledMode = amoledMode,
            ambientModeEnabled = ambientEnabled,
            playerSettings = playerSettings,
            p2pEnabled = p2pEnabled
        )
    }

    private data class AppearanceAndPlaybackSlice(
        val amoledMode: Boolean = false,
        val ambientModeEnabled: Boolean = false,
        val playerSettings: PlayerSettings = PlayerSettings(),
        val p2pEnabled: Boolean = false
    )

    internal val dynamicState: StateFlow<SettingsSearchDynamicState> = combine(
        combine(layoutCoreFlow, layoutCardsFlow, layoutDetailFlow) { core, cards, detail ->
            Triple(core, cards, detail)
        },
        appearanceAndPlaybackFlow,
        integrationsFlow,
        accountTrackingFlow
    ) { (core, cards, detail), appearancePlayback, integrations, accountTracking ->
        SettingsSearchDynamicState(
            amoledMode = appearancePlayback.amoledMode,
            ambientModeEnabled = appearancePlayback.ambientModeEnabled,
            selectedHomeLayout = core.selectedHomeLayout,
            heroSectionEnabled = core.heroSectionEnabled,
            modernSidebarEnabled = core.modernSidebarEnabled,
            discoverLocation = core.discoverLocation,
            continueWatchingEnabled = core.continueWatchingEnabled,
            useEpisodeThumbnailsInCw = cards.useEpisodeThumbnailsInCw,
            focusedPosterBackdropExpandEnabled = cards.focusedPosterBackdropExpandEnabled,
            focusedPosterBackdropTrailerEnabled = cards.focusedPosterBackdropTrailerEnabled,
            modernLandscapePostersEnabled = cards.modernLandscapePostersEnabled,
            cardDepthEnabled = cards.cardDepthEnabled,
            customPosterActive = detail.customPosterActive,
            detailPageTrailerAutoplayEnabled = detail.detailPageTrailerAutoplayEnabled,
            detailPageTrailerPlayInBackground = detail.detailPageTrailerPlayInBackground,
            streamBadgeShowInPlayer = detail.streamBadgeShowInPlayer,
            streamBadgeHasImport = detail.streamBadgeHasImport,
            playerSettings = appearancePlayback.playerSettings,
            p2pEnabled = appearancePlayback.p2pEnabled,
            debridHasResolverProvider = integrations.debridHasResolverProvider,
            debridEnabled = integrations.debridEnabled,
            debridHasMultipleResolvers = integrations.debridHasMultipleResolvers,
            debridInstantPlaybackLimit = integrations.debridInstantPlaybackLimit,
            usenetHoleFilling = integrations.usenetHoleFilling,
            tmdbEnabled = integrations.tmdbEnabled,
            mdbListEnabled = integrations.mdbListEnabled,
            mdbListRatingOrder = integrations.mdbListRatingOrder,
            animeSkipEnabled = integrations.animeSkipEnabled,
            traktConnected = accountTracking.traktConnected,
            simklConnected = accountTracking.simklConnected,
            mdbListConnected = accountTracking.mdbListConnected,
            traktWatchProgressActive = accountTracking.traktWatchProgressActive,
            hasAvailableRatingSources = accountTracking.hasAvailableRatingSources,
            isSignedIn = accountTracking.isSignedIn
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsSearchDynamicState()
    )
}
