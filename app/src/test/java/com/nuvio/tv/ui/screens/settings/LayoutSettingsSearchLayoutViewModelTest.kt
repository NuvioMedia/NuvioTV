package com.nuvio.tv.ui.screens.settings

import android.content.Context
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.sync.HomeCatalogSettingsSyncService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LayoutSettingsSearchLayoutViewModelTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun `search layout events update uiState and persist through LayoutPreferenceDataStore`() = runTest {
        val followHomeFlow = MutableStateFlow(true)
        val searchLayoutFlow = MutableStateFlow(HomeLayout.MODERN)
        val searchFullScreenFlow = MutableStateFlow(false)
        val searchGradientFlow = MutableStateFlow(false)
        val discoverFollowHomeFlow = MutableStateFlow(true)
        val discoverLayoutFlow = MutableStateFlow(HomeLayout.MODERN)
        val discoverFullScreenFlow = MutableStateFlow(false)
        val discoverGradientFlow = MutableStateFlow(false)
        val layoutPrefs = mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { selectedLayout } returns flowOf(HomeLayout.MODERN)
            every { searchLayoutFollowHome } returns followHomeFlow
            every { searchLayout } returns searchLayoutFlow
            every { searchModernHeroFullScreenBackdropEnabled } returns searchFullScreenFlow
            every { searchClassicFocusGradientEnabled } returns searchGradientFlow
            every { discoverLayoutFollowHome } returns discoverFollowHomeFlow
            every { discoverLayout } returns discoverLayoutFlow
            every { discoverModernHeroFullScreenBackdropEnabled } returns discoverFullScreenFlow
            every { discoverClassicFocusGradientEnabled } returns discoverGradientFlow
            every { heroCatalogSelections } returns flowOf(emptyList())
            every { customPosterEnabledScreens } returns flowOf(emptySet())
        }
        val streamBadgeStore = mockk<StreamBadgeSettingsDataStore>(relaxed = true) {
            every { settings } returns flowOf(StreamBadgeSettingsUiState().settings)
        }
        val viewModel = LayoutSettingsViewModel(
            context = mockk<Context>(relaxed = true),
            layoutPreferenceDataStore = layoutPrefs,
            streamBadgeSettingsDataStore = streamBadgeStore,
            traktSettingsDataStore = mockk<TraktSettingsDataStore>(relaxed = true),
            trailerSettingsDataStore = mockk<TrailerSettingsDataStore>(relaxed = true),
            addonRepository = mockk<AddonRepository>(relaxed = true) {
                every { getInstalledAddons() } returns flowOf(emptyList())
            },
            metaRepository = mockk<MetaRepository>(relaxed = true),
            homeCatalogSettingsSyncService = mockk<HomeCatalogSettingsSyncService>(relaxed = true)
        )
        runCurrent()

        assertTrue(viewModel.uiState.value.searchLayoutFollowHome)
        assertEquals(HomeLayout.MODERN, viewModel.uiState.value.searchLayout)

        viewModel.onEvent(LayoutSettingsEvent.SetSearchLayoutFollowHome(false))
        followHomeFlow.value = false
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setSearchLayoutFollowHome(false) }
        assertFalse(viewModel.uiState.value.searchLayoutFollowHome)

        viewModel.onEvent(LayoutSettingsEvent.SelectSearchLayout(HomeLayout.GRID))
        searchLayoutFlow.value = HomeLayout.GRID
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setSearchLayout(HomeLayout.GRID) }
        assertEquals(HomeLayout.GRID, viewModel.uiState.value.searchLayout)

        viewModel.onEvent(LayoutSettingsEvent.SetSearchModernHeroFullScreenBackdropEnabled(true))
        searchFullScreenFlow.value = true
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setSearchModernHeroFullScreenBackdropEnabled(true) }
        assertTrue(viewModel.uiState.value.searchModernHeroFullScreenBackdropEnabled)

        viewModel.onEvent(LayoutSettingsEvent.SetSearchClassicFocusGradientEnabled(true))
        searchGradientFlow.value = true
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setSearchClassicFocusGradientEnabled(true) }
        assertTrue(viewModel.uiState.value.searchClassicFocusGradientEnabled)

        viewModel.onEvent(LayoutSettingsEvent.SetDiscoverLayoutFollowHome(false))
        discoverFollowHomeFlow.value = false
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setDiscoverLayoutFollowHome(false) }
        assertFalse(viewModel.uiState.value.discoverLayoutFollowHome)

        viewModel.onEvent(LayoutSettingsEvent.SelectDiscoverLayout(HomeLayout.CLASSIC))
        discoverLayoutFlow.value = HomeLayout.CLASSIC
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setDiscoverLayout(HomeLayout.CLASSIC) }
        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.discoverLayout)

        viewModel.onEvent(LayoutSettingsEvent.SetDiscoverModernHeroFullScreenBackdropEnabled(true))
        discoverFullScreenFlow.value = true
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setDiscoverModernHeroFullScreenBackdropEnabled(true) }
        assertTrue(viewModel.uiState.value.discoverModernHeroFullScreenBackdropEnabled)

        viewModel.onEvent(LayoutSettingsEvent.SetDiscoverClassicFocusGradientEnabled(true))
        discoverGradientFlow.value = true
        runCurrent()
        coVerify(exactly = 1) { layoutPrefs.setDiscoverClassicFocusGradientEnabled(true) }
        assertTrue(viewModel.uiState.value.discoverClassicFocusGradientEnabled)
    }
}
