package com.nuvio.tv.ui.screens.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.EpisodeShuffleProfile
import com.nuvio.tv.data.local.EpisodeShuffleStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.DetailImdbRatingsVisibility
import com.nuvio.tv.domain.model.EpisodeShuffle
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class HomeSmoothnessStartupTest {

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
    fun `initial layout preferences publish immediately without 300ms startup debounce`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val layoutFlow = MutableStateFlow(HomeLayout.MODERN)
        val layoutStore = createLayoutStore(layoutFlow)
        val viewModel = newViewModel(layoutPreferenceDataStore = layoutStore)
        try {
            viewModel.observeLayoutPreferencesPipeline()
            // Virtual time is still 0 ms — initial layout preferences must publish immediately.
            runCurrent()
            assertTrue(viewModel._uiState.value.layoutPreferencesReady)
            assertEquals(HomeLayout.MODERN, viewModel._uiState.value.homeLayout)

            // Subsequent changes must still be debounced by 300 ms.
            layoutFlow.value = HomeLayout.CLASSIC
            advanceTimeBy(250)
            runCurrent()
            assertEquals(HomeLayout.MODERN, viewModel._uiState.value.homeLayout)

            advanceTimeBy(60)
            runCurrent()
            assertEquals(HomeLayout.CLASSIC, viewModel._uiState.value.homeLayout)
        } finally {
            viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `modern home presentation pipeline stays idle in Classic layout and builds when switching to Modern`() = runBlocking {
        val viewModel = newViewModel()
        val sampleItem = MetaPreview(
            id = "tt001",
            type = ContentType.MOVIE,
            name = "Sample Movie",
            poster = "https://example.com/poster.jpg",
            posterShape = PosterShape.POSTER,
            background = "https://example.com/bg.jpg",
            logo = null,
            description = "Description",
            releaseInfo = "2025",
            imdbRating = 8.1f,
            genres = listOf("Drama")
        )
        val sampleRow = CatalogRow(
            addonId = "cinemeta",
            addonName = "Cinemeta",
            addonBaseUrl = "https://v3-cinemeta.strem.io",
            catalogId = "top",
            catalogName = "Popular",
            type = ContentType.MOVIE,
            items = listOf(sampleItem)
        )

        viewModel.catalogsLoadInProgress = false
        viewModel._uiState.value = HomeUiState(
            homeLayout = HomeLayout.CLASSIC,
            layoutPreferencesReady = true,
            isLoading = false,
            catalogRows = listOf(sampleRow),
            homeRows = listOf(HomeRow.Catalog(sampleRow))
        )
        viewModel.observeModernHomePresentationPipeline()

        delay(250)
        assertTrue(
            "Modern presentation should not build while in Classic layout",
            viewModel.modernHomePresentation.value.rows.list.isEmpty()
        )
        assertFalse(viewModel.hasModernPresentationRows.value)

        viewModel._uiState.value = viewModel._uiState.value.copy(homeLayout = HomeLayout.MODERN)
        val built = withTimeout(2_000) {
            viewModel.modernHomePresentation.first { it.rows.list.isNotEmpty() }
        }
        assertTrue(built.rows.list.isNotEmpty())
        assertTrue(viewModel.hasModernPresentationRows.value)

        // Switching away from Modern clears stale presentation rows.
        viewModel._uiState.value = viewModel._uiState.value.copy(homeLayout = HomeLayout.CLASSIC)
        withTimeout(2_000) {
            viewModel.modernHomePresentation.first { it.rows.list.isEmpty() }
        }
        assertFalse(viewModel.hasModernPresentationRows.value)
    }

    @Test
    fun `disabled episode shuffle skips subscribing to watchedItems and allProgress`() = runBlocking {
        val watchedSubscriptions = AtomicInteger(0)
        val progressSubscriptions = AtomicInteger(0)
        val seedsSubscriptions = AtomicInteger(0)

        val watchProgressRepository = mockk<WatchProgressRepository>(relaxed = true) {
            every { watchedItems } returns flowOf(emptyList<WatchedItem>()).onStart {
                watchedSubscriptions.incrementAndGet()
            }
            every { allProgress } returns flowOf(emptyList<WatchProgress>()).onStart {
                progressSubscriptions.incrementAndGet()
            }
            every { observeNextUpSeeds() } returns flowOf(emptyList<WatchProgress>()).onStart {
                seedsSubscriptions.incrementAndGet()
            }
        }

        val viewModel = newViewModel(watchProgressRepository = watchProgressRepository)
        val stateFlow = viewModel.uiState
        viewModel._uiState.value = HomeUiState(
            isLoading = false,
            layoutPreferencesReady = true
        )
        withTimeout(2_000) {
            stateFlow.first { it.layoutPreferencesReady && !it.isLoading }
        }

        assertEquals(0, watchedSubscriptions.get())
        assertEquals(0, progressSubscriptions.get())
        assertEquals(0, seedsSubscriptions.get())
    }

    @Test
    fun `ContinueWatchingEnrichmentCache caches snapshots in memory and invalidates on external file removal`() = runBlocking {
        val tempDir = Files.createTempDirectory("cw_cache_test").toFile()
        try {
            val activeProfileId = MutableStateFlow(1)
            val context = mockk<Context>(relaxed = true) {
                every { filesDir } returns tempDir
            }
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            val cache = ContinueWatchingEnrichmentCache(context, profileManager)

            val nextUp = listOf(
                CachedNextUpItem(
                    contentId = "tt1",
                    contentType = "series",
                    name = "Show",
                    poster = null,
                    backdrop = null,
                    logo = null,
                    videoId = "tt1:1:2",
                    season = 1,
                    episode = 2,
                    episodeTitle = "Ep 2",
                    thumbnail = null,
                    lastWatched = 100L,
                    sortTimestamp = 100L
                )
            )
            val inProgress = listOf(
                CachedInProgressItem(
                    contentId = "tt2",
                    contentType = "movie",
                    name = "Movie",
                    poster = null,
                    backdrop = null,
                    logo = null,
                    videoId = "tt2",
                    season = null,
                    episode = null,
                    episodeTitle = null,
                    position = 50L,
                    duration = 100L,
                    lastWatched = 200L,
                    progressPercent = 0.5f
                )
            )

            cache.saveNextUpSnapshot(nextUp, force = true)
            cache.saveInProgressSnapshot(inProgress, force = true)
            cache.saveNoNextUpSeeds(mapOf("tt3" to 999L))

            assertEquals(nextUp, cache.getNextUpSnapshot())
            assertEquals(inProgress, cache.getInProgressSnapshot())
            assertEquals(mapOf("tt3" to 999L), cache.getNoNextUpSeeds())

            // Simulate external deletion (e.g. ProfileManager or AccountLocalDataResetService).
            File(tempDir, "cw_enrichment/nextup_1.json").delete()
            assertEquals(emptyList<CachedNextUpItem>(), cache.getNextUpSnapshot())

            // Profile switch isolates cache entries.
            activeProfileId.value = 2
            assertEquals(emptyList<CachedInProgressItem>(), cache.getInProgressSnapshot())
            activeProfileId.value = 1
            assertEquals(inProgress, cache.getInProgressSnapshot())

            cache.clearAll()
            assertEquals(emptyList<CachedInProgressItem>(), cache.getInProgressSnapshot())
            assertEquals(emptyMap<String, Long>(), cache.getNoNextUpSeeds())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `selectEagerHomeCatalogs picks first four home catalogs plus hero-only catalogs and respects disabled keys`() {
        val catalogs = (1..6).map { i ->
            com.nuvio.tv.domain.model.CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "cat$i",
                name = "Catalog $i",
                rawType = "movie"
            )
        }
        val addon = com.nuvio.tv.domain.model.Addon(
            id = "addon1",
            name = "Addon 1",
            version = "1.0",
            description = null,
            logo = null,
            baseUrl = "https://example.com",
            catalogs = catalogs,
            types = listOf(ContentType.MOVIE),
            resources = emptyList()
        )
        val eager = selectEagerHomeCatalogs(
            addons = listOf(addon),
            disabledHomeCatalogKeys = setOf("addon1_movie_cat2"),
            heroCatalogKeys = setOf("addon1_movie_cat6"),
            homeLayout = HomeLayout.MODERN
        )
        assertEquals(listOf("cat1", "cat3", "cat4", "cat5", "cat6"), eager.map { it.second.id })
    }

    private fun createLayoutStore(layoutFlow: MutableStateFlow<HomeLayout>): LayoutPreferenceDataStore {
        return mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { selectedLayout } returns layoutFlow
            every { heroCatalogSelections } returns MutableStateFlow(emptyList())
            every { heroSectionEnabled } returns MutableStateFlow(true)
            every { posterLabelsEnabled } returns MutableStateFlow(true)
            every { modernPosterLabelsEnabled } returns MutableStateFlow(false)
            every { catalogAddonNameEnabled } returns MutableStateFlow(true)
            every { catalogTypeSuffixEnabled } returns MutableStateFlow(true)
            every { classicFocusGradientEnabled } returns MutableStateFlow(false)
            every { hideUnreleasedContent } returns MutableStateFlow(false)
            every { showFullReleaseDate } returns MutableStateFlow(true)
            every { focusedPosterBackdropExpandEnabled } returns MutableStateFlow(false)
            every { focusedPosterBackdropExpandDelaySeconds } returns MutableStateFlow(3)
            every { focusedPosterBackdropTrailerEnabled } returns MutableStateFlow(false)
            every { focusedPosterBackdropTrailerMuted } returns MutableStateFlow(true)
            every { focusedPosterBackdropTrailerPlaybackTarget } returns MutableStateFlow(
                FocusedPosterTrailerPlaybackTarget.HERO_MEDIA
            )
            every { posterCardWidthDp } returns MutableStateFlow(126)
            every { posterCardHeightDp } returns MutableStateFlow(189)
            every { posterCardCornerRadiusDp } returns MutableStateFlow(12)
            every { modernLandscapePostersEnabled } returns MutableStateFlow(false)
            every { modernHeroFullScreenBackdropEnabled } returns MutableStateFlow(false)
            every { homeImdbRatingsVisibility } returns MutableStateFlow(HomeImdbRatingsVisibility.SHOW_ALL)
            every { alwaysShowLandscapeClearlogo } returns MutableStateFlow(false)
            every { detailImdbRatingsVisibility } returns MutableStateFlow(DetailImdbRatingsVisibility.SHOW_ALL)
            every { heroDescriptionAutoScrollEnabled } returns MutableStateFlow(false)
            every { showUnairedNextUp } returns MutableStateFlow(true)
            every { showPremieresInCw } returns MutableStateFlow(false)
        }
    }

    private fun newViewModel(
        layoutPreferenceDataStore: LayoutPreferenceDataStore = createLayoutStore(MutableStateFlow(HomeLayout.MODERN)),
        watchProgressRepository: WatchProgressRepository = mockk(relaxed = true) {
            every { watchedItems } returns MutableStateFlow(emptyList())
            every { allProgress } returns MutableStateFlow(emptyList())
            every { observeNextUpSeeds() } returns MutableStateFlow(emptyList())
        }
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
        val traktSettingsDataStore = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { continueWatchingDaysCap } returns MutableStateFlow(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            every { dismissedNextUpKeys } returns MutableStateFlow(emptySet())
        }
        val calendarRepository = mockk<CalendarRepository>(relaxed = true) {
            every { premieres } returns flowOf(emptyList())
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
