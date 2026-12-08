package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.EpisodeShuffleProfile
import com.nuvio.tv.data.local.EpisodeShuffleStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.EpisodeShuffle
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class HomeLibraryPremieresStartupTest {

    private val created = mutableListOf<HomeViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() = runBlocking {
        created.forEach { viewModel ->
            viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
        created.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `home uiState emits loaded content without waiting for premieres flow`() = runBlocking {
        val pendingPremieres = flow<List<CalendarSeries>> { awaitCancellation() }
        val viewModel = newViewModel(premieresFlow = pendingPremieres)
        val expectedRow = CatalogRow(
            addonId = "test.addon",
            addonName = "Test Addon",
            addonBaseUrl = "https://addon.example",
            catalogId = "popular",
            catalogName = "Popular",
            type = ContentType.SERIES,
            items = emptyList()
        )

        val stateFlow = viewModel.uiState
        viewModel._uiState.value = HomeUiState(
            catalogRows = listOf(expectedRow),
            isLoading = false,
            layoutPreferencesReady = true
        )

        val emitted = withTimeout(2_000) {
            stateFlow.first { it.layoutPreferencesReady && !it.isLoading }
        }
        assertFalse(emitted.isLoading)
        assertTrue(emitted.layoutPreferencesReady)
        assertEquals(listOf(expectedRow), emitted.catalogRows)
    }

    @Test
    fun `late premieres emission merges into home uiState after initial render`() = runBlocking {
        val premieres = MutableStateFlow<List<CalendarSeries>>(emptyList())
        val viewModel = newViewModel(premieresFlow = premieres)

        val stateFlow = viewModel.uiState
        viewModel._uiState.value = HomeUiState(
            isLoading = false,
            layoutPreferencesReady = true,
            continueWatchingEnabled = true
        )
        withTimeout(2_000) {
            stateFlow.first { it.layoutPreferencesReady && !it.isLoading }
        }

        val airedRecently = Instant.now().minusSeconds(24 * 3_600L).toString()
        premieres.value = listOf(
            CalendarSeries(
                contentId = "tt-premiere",
                contentType = "series",
                name = "Premiere Show",
                episodes = listOf(
                    CalendarEpisode(
                        videoId = "tt-premiere:1:1",
                        season = 1,
                        episode = 1,
                        released = airedRecently
                    )
                ),
                fetchedAt = System.currentTimeMillis(),
                nextRefreshAt = System.currentTimeMillis() + 86_400_000L
            )
        )

        val updated = withTimeout(2_000) {
            stateFlow.first { state ->
                state.continueWatchingItems.any { it.contentId() == "tt-premiere" }
            }
        }
        assertEquals(listOf("tt-premiere"), updated.continueWatchingItems.map { it.contentId() })
    }

    @Test
    fun `disabling premieres in Continue Watching skips subscribing to calendar premieres`() = runBlocking {
        val subscriptions = AtomicInteger(0)
        val trackedPremieres = flow<List<CalendarSeries>> { awaitCancellation() }
            .onStart { subscriptions.incrementAndGet() }
        val viewModel = newViewModel(
            premieresFlow = trackedPremieres,
            showPremieresInCw = MutableStateFlow(false)
        )

        val stateFlow = viewModel.uiState
        viewModel._uiState.value = HomeUiState(
            isLoading = false,
            layoutPreferencesReady = true
        )

        val emitted = withTimeout(2_000) {
            stateFlow.first { it.layoutPreferencesReady && !it.isLoading }
        }
        assertTrue(emitted.continueWatchingItems.isEmpty())
        assertEquals(0, subscriptions.get())
    }

    private fun newViewModel(
        premieresFlow: Flow<List<CalendarSeries>>,
        showPremieresInCw: Flow<Boolean> = MutableStateFlow(true)
    ): HomeViewModel {
        val profileManager = mockk<ProfileManager>(relaxed = true) {
            every { activeProfileReady } returns MutableStateFlow(false)
            every { activeProfileId } returns MutableStateFlow(1)
        }
        val cwEnrichmentCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true) {
            every { cacheCleared } returns MutableStateFlow(0)
        }
        val episodeShuffleStore = mockk<EpisodeShuffleStore>(relaxed = true) {
            every { profiles } returns MutableStateFlow(EpisodeShuffleProfile(profileId = 1))
        }
        val watchProgressRepository = mockk<WatchProgressRepository>(relaxed = true) {
            every { watchedItems } returns MutableStateFlow(emptyList())
            every { allProgress } returns MutableStateFlow(emptyList())
            every { observeNextUpSeeds() } returns MutableStateFlow(emptyList())
        }
        val traktSettingsDataStore = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { continueWatchingDaysCap } returns MutableStateFlow(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            every { dismissedNextUpKeys } returns MutableStateFlow(emptySet())
        }
        val layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { showUnairedNextUp } returns MutableStateFlow(true)
            every { this@mockk.showPremieresInCw } returns showPremieresInCw
        }
        val calendarRepository = mockk<CalendarRepository>(relaxed = true) {
            every { premieres } returns premieresFlow
            every { premiereRefreshIds } returns flowOf(emptySet())
        }

        val viewModel = HomeViewModel(
            episodeShuffleStore = episodeShuffleStore,
            episodeShuffle = EpisodeShuffle(),
            appContext = mockk(relaxed = true),
            addonRepository = mockk(relaxed = true),
            startupSyncService = mockk(relaxed = true),
            catalogRepository = mockk(relaxed = true),
            watchProgressRepository = watchProgressRepository,
            libraryRepository = mockk(relaxed = true),
            metaRepository = mockk(relaxed = true),
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPreferenceDataStore,
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = traktSettingsDataStore,
            authSessionNoticeDataStore = mockk(relaxed = true),
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            mdbListRepository = mockk(relaxed = true),
            imdbEpisodeRatingsRepository = mockk(relaxed = true),
            trailerService = mockk(relaxed = true),
            watchedSeriesStateHolder = mockk(relaxed = true),
            cwEnrichmentCache = cwEnrichmentCache,
            profileManager = profileManager,
            tvRecommendationManager = mockk(relaxed = true),
            simklSyncRepository = mockk(relaxed = true),
            simklRewatchWriter = mockk(relaxed = true),
            serverCatalog = mockk(relaxed = true),
            calendarRepository = calendarRepository,
            trailerPlayerPool = mockk(relaxed = true),
            backgroundTrailerController = mockk(relaxed = true)
        )
        viewModel.startupGracePeriodActive = false
        viewModel.currentTmdbSettings = TmdbSettings(enabled = false)
        created += viewModel
        return viewModel
    }
}
