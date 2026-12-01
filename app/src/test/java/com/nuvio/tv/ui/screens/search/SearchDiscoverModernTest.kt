package com.nuvio.tv.ui.screens.search

import android.content.Context
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.BackgroundTrailerController
import com.nuvio.tv.core.player.TrailerPlayerPool
import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.DiscoverSelectionDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.SearchHistoryDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.trailer.TrailerPlaybackSource
import com.nuvio.tv.data.trailer.TrailerService
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchDiscoverModernTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `ensureDiscoverModernLoaded observes modern layout and trailer settings`() = runTest(mainDispatcher) {
        val layoutPrefs = mockLayoutPreferences(
            trailerEnabled = true,
            trailerMuted = false,
            target = FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD,
            landscapePosters = true,
            modernLabels = true,
            fullScreenHero = true
        )
        val viewModel = newViewModel(
            layoutPreferences = layoutPrefs,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = true),
            mdbListSettings = MDBListSettings(enabled = true, showOnHero = true)
        )

        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.focusedPosterBackdropTrailerEnabled)
        assertEquals(false, state.focusedPosterBackdropTrailerMuted)
        assertEquals(FocusedPosterTrailerPlaybackTarget.EXPANDED_CARD, state.focusedPosterBackdropTrailerPlaybackTarget)
        assertTrue(state.modernLandscapePostersEnabled)
        assertTrue(state.modernPosterLabelsEnabled)
        assertTrue(state.modernHeroFullScreenBackdropEnabled)
        assertTrue(state.heroEnrichmentEnabled)
        assertTrue(state.mdbListShowOnHero)
    }

    @Test
    fun `onDiscoverItemFocus enriches item and clears enriching marker`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        coEvery { tmdbService.ensureTmdbId("tt1234567", "movie") } returns "42"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "42", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Titolo Localizzato",
            description = "Descrizione arricchita",
            genres = listOf("Sci-Fi"),
            backdrop = "https://img.test/backdrop.jpg",
            logo = "https://img.test/logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2024",
            rating = null,
            runtimeMinutes = 128,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = "PG-13",
            status = null,
            countries = null,
            language = null,
            collectionId = null,
            collectionName = null
        )

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(),
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = true, language = "it")
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)

        val item = MetaPreview(
            id = "tt1234567",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Original Title",
            poster = "https://img.test/poster.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = 7.5f,
            genres = emptyList()
        )

        viewModel.onDiscoverItemFocus(item)
        advanceTimeBy(300)
        runCurrent()
        val enrichedMap = viewModel.enrichedPreviews.first { "tt1234567" in it }
        viewModel.enrichingItemId.first { it == null }

        val enriched = enrichedMap["tt1234567"]
        assertEquals("Titolo Localizzato", enriched?.name)
        assertEquals("Descrizione arricchita", enriched?.description)
        assertEquals("https://img.test/logo.png", enriched?.logo)
        assertEquals("https://img.test/backdrop.jpg", enriched?.backdropUrl)
        assertNull(viewModel.enrichingItemId.value)
    }

    @Test
    fun `requestDiscoverTrailerPreview resolves urls and handoff respects setting`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val trailerService = mockk<TrailerService>(relaxed = true)
        val backgroundTrailerController = mockk<BackgroundTrailerController>(relaxed = true)
        val trailerPlayerPool = mockk<TrailerPlayerPool>(relaxed = true)
        coEvery { tmdbService.ensureTmdbId("tt999", "movie") } returns "999"
        coEvery {
            trailerService.getTrailerPlaybackSource(
                title = "Demo Movie",
                year = "2025",
                tmdbId = "999",
                type = "movie"
            )
        } returns TrailerPlaybackSource(
            videoUrl = "https://video.test/trailer.mp4",
            audioUrl = "https://audio.test/trailer.m4a",
            youtubeKey = "abc123xyz00"
        )
        every {
            backgroundTrailerController.beginTransfer(
                "tt999",
                "https://video.test/trailer.mp4",
                "https://audio.test/trailer.m4a",
                "abc123xyz00"
            )
        } returns true

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(continueInDetails = true),
            tmdbService = tmdbService,
            trailerService = trailerService,
            backgroundTrailerController = backgroundTrailerController,
            trailerPlayerPool = trailerPlayerPool
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)

        viewModel.requestDiscoverTrailerPreview(
            itemId = "tt999",
            title = "Demo Movie",
            releaseInfo = "2025",
            apiType = "movie"
        )
        advanceTimeBy(250)
        runCurrent()
        val urls = viewModel.trailerPreviewUrls.first { "tt999" in it }

        assertEquals("https://video.test/trailer.mp4", urls["tt999"])
        assertEquals("https://audio.test/trailer.m4a", viewModel.trailerPreviewAudioUrls.value["tt999"])

        viewModel.beginDiscoverTrailerHandoff("tt999")
        verify(exactly = 1) {
            backgroundTrailerController.beginTransfer(
                "tt999",
                "https://video.test/trailer.mp4",
                "https://audio.test/trailer.m4a",
                "abc123xyz00"
            )
        }
    }

    @Test
    fun `ensureDiscoverLoaded updates discover types when a new addon with tv type is installed`() = runTest(mainDispatcher) {
        val initialAddon = Addon(
            id = "cinemeta",
            name = "Cinemeta",
            version = "1.0.0",
            description = null,
            logo = null,
            baseUrl = "https://cinemeta.test",
            catalogs = listOf(
                CatalogDescriptor(type = ContentType.MOVIE, rawType = "movie", id = "top", name = "Top Movies"),
                CatalogDescriptor(type = ContentType.SERIES, rawType = "series", id = "top", name = "Top Series")
            ),
            types = listOf(ContentType.MOVIE, ContentType.SERIES),
            resources = emptyList()
        )
        val tvAddon = Addon(
            id = "live-tv",
            name = "Live TV",
            version = "1.0.0",
            description = null,
            logo = null,
            baseUrl = "https://livetv.test",
            catalogs = listOf(
                CatalogDescriptor(type = ContentType.TV, rawType = "tv", id = "channels", name = "Channels")
            ),
            types = listOf(ContentType.TV),
            resources = emptyList()
        )
        val installedAddons = MutableStateFlow(listOf(initialAddon))
        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(),
            installedAddonsFlow = installedAddons
        )

        viewModel.ensureDiscoverModernLoaded()
        advanceUntilIdle()
        assertEquals(
            listOf("movie", "series"),
            viewModel.uiState.value.discoverCatalogs.map { it.type }.distinct()
        )

        installedAddons.value = listOf(initialAddon, tvAddon)
        advanceUntilIdle()
        assertEquals(
            listOf("movie", "series", "tv"),
            viewModel.uiState.value.discoverCatalogs.map { it.type }.distinct()
        )
    }

    @Test
    fun `onDiscoverItemFocus fetches external meta without sourceAddonBaseUrl when discover item lacks metadata`() = runTest(mainDispatcher) {
        val metaRepo = mockk<MetaRepository>(relaxed = true)
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt5556667", "https://cinemeta.test")
        } returns flowOf(NetworkResult.Error("Source addon sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt5556667", null)
        } returns flowOf(
            NetworkResult.Success(
                com.nuvio.tv.domain.model.Meta(
                    id = "tt5556667",
                    type = ContentType.MOVIE,
                    name = "Sparse Discover Movie",
                    poster = "https://img.test/discover_poster.jpg",
                    posterShape = PosterShape.POSTER,
                    background = "https://img.test/discover_backdrop.jpg",
                    logo = "https://img.test/discover_logo.png",
                    description = "Descrizione Discover da meta",
                    releaseInfo = "2024",
                    imdbRating = 8.1f,
                    genres = listOf("Drama"),
                    runtime = "112 min",
                    director = emptyList(),
                    cast = emptyList(),
                    videos = emptyList(),
                    country = null,
                    awards = null,
                    language = "it",
                    links = emptyList()
                )
            )
        )

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(preferExternalMetaAddonDetail = true),
            metaRepository = metaRepo,
            tmdbSettings = TmdbSettings(enabled = false, modernHomeEnabled = false)
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        runCurrent()

        val sparseDiscoverItem = MetaPreview(
            id = "tt5556667",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Sparse Discover Movie",
            poster = "https://img.test/discover_poster.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList(),
            sourceAddonBaseUrl = "https://cinemeta.test"
        )
        viewModel._uiState.update { it.copy(discoverResults = listOf(sparseDiscoverItem)) }

        viewModel.onDiscoverItemFocus(sparseDiscoverItem)
        advanceTimeBy(300)
        runCurrent()
        val enrichedMap = viewModel.enrichedPreviews.first { "tt5556667" in it }
        viewModel.enrichingItemId.first { it == null }

        val enriched = enrichedMap["tt5556667"]
        assertEquals("Descrizione Discover da meta", enriched?.description)
        assertEquals("https://img.test/discover_backdrop.jpg", enriched?.background)
        assertEquals("https://img.test/discover_logo.png", enriched?.logo)
        assertEquals(8.1f, enriched?.imdbRating)
    }

    private fun mockLayoutPreferences(
        trailerEnabled: Boolean = false,
        trailerMuted: Boolean = true,
        target: FocusedPosterTrailerPlaybackTarget = FocusedPosterTrailerPlaybackTarget.HERO_MEDIA,
        landscapePosters: Boolean = false,
        modernLabels: Boolean = false,
        fullScreenHero: Boolean = false,
        continueInDetails: Boolean = false,
        preferExternalMetaAddonDetail: Boolean = false
    ): LayoutPreferenceDataStore {
        val prefs = mockk<LayoutPreferenceDataStore>()
        every { prefs.discoverLocation } returns flowOf(DiscoverLocation.IN_SIDEBAR)
        every { prefs.posterCardWidthDp } returns flowOf(126)
        every { prefs.posterLabelsEnabled } returns flowOf(true)
        every { prefs.catalogAddonNameEnabled } returns flowOf(true)
        every { prefs.posterCardHeightDp } returns flowOf(189)
        every { prefs.posterCardCornerRadiusDp } returns flowOf(12)
        every { prefs.catalogTypeSuffixEnabled } returns flowOf(true)
        every { prefs.hideUnreleasedContent } returns flowOf(false)
        every { prefs.focusedPosterBackdropExpandEnabled } returns flowOf(true)
        every { prefs.focusedPosterBackdropExpandDelaySeconds } returns flowOf(2)
        every { prefs.focusedPosterBackdropTrailerEnabled } returns flowOf(trailerEnabled)
        every { prefs.focusedPosterBackdropTrailerMuted } returns flowOf(trailerMuted)
        every { prefs.focusedPosterBackdropTrailerPlaybackTarget } returns flowOf(target)
        every { prefs.modernLandscapePostersEnabled } returns flowOf(landscapePosters)
        every { prefs.alwaysShowLandscapeClearlogo } returns flowOf(false)
        every { prefs.modernPosterLabelsEnabled } returns flowOf(modernLabels)
        every { prefs.modernHeroFullScreenBackdropEnabled } returns flowOf(fullScreenHero)
        every { prefs.heroDescriptionAutoScrollEnabled } returns flowOf(false)
        every { prefs.homeImdbRatingsVisibility } returns flowOf(HomeImdbRatingsVisibility.SHOW_ALL)
        every { prefs.showFullReleaseDate } returns flowOf(true)
        every { prefs.focusedPosterTrailerContinueInDetails } returns flowOf(continueInDetails)
        every { prefs.preferExternalMetaAddonDetail } returns MutableStateFlow(preferExternalMetaAddonDetail)
        return prefs
    }

    private fun newViewModel(
        layoutPreferences: LayoutPreferenceDataStore,
        installedAddonsFlow: Flow<List<Addon>> = flowOf(emptyList()),
        metaRepository: MetaRepository? = null,
        tmdbService: TmdbService = mockk(relaxed = true),
        tmdbMetadataService: TmdbMetadataService = mockk(relaxed = true),
        tmdbSettings: TmdbSettings = TmdbSettings(),
        mdbListSettings: MDBListSettings = MDBListSettings(),
        trailerService: TrailerService = mockk(relaxed = true),
        trailerPlayerPool: TrailerPlayerPool = mockk(relaxed = true),
        backgroundTrailerController: BackgroundTrailerController = mockk(relaxed = true)
    ): SearchViewModel {
        val addonRepo = mockk<AddonRepository>()
        every { addonRepo.getInstalledAddons() } returns installedAddonsFlow
        val catalogRepo = mockk<CatalogRepository>(relaxed = true)
        val resolvedMetaRepo = metaRepository ?: mockk<MetaRepository>(relaxed = true).also {
            every { it.getMetaFromAllAddons(any(), any(), any()) } returns flowOf(NetworkResult.Error("none"))
        }
        val history = mockk<SearchHistoryDataStore>(relaxed = true)
        every { history.recentSearches } returns flowOf(emptyList())
        val watchProgress = mockk<WatchProgressRepository>(relaxed = true)
        every { watchProgress.observeWatchedMovieIds() } returns flowOf(emptySet())
        every { watchProgress.getAllEpisodeProgress(any()) } returns flowOf(emptyMap())
        val watchedSeries = mockk<WatchedSeriesStateHolder>()
        every { watchedSeries.fullyWatchedSeriesIds } returns MutableStateFlow(emptySet())
        val tmdbSettingsStore = mockk<TmdbSettingsDataStore>()
        every { tmdbSettingsStore.settings } returns MutableStateFlow(tmdbSettings)
        val mdbSettingsStore = mockk<MDBListSettingsDataStore>()
        every { mdbSettingsStore.settings } returns MutableStateFlow(mdbListSettings)
        val mdbRepo = mockk<MDBListRepository>(relaxed = true)
        every { mdbRepo.isAvailable(any()) } returns mdbListSettings.enabled

        return SearchViewModel(
            addonRepository = addonRepo,
            catalogRepository = catalogRepo,
            metaRepository = resolvedMetaRepo,
            discoverSelectionDataStore = mockk<DiscoverSelectionDataStore>(relaxed = true),
            layoutPreferenceDataStore = layoutPreferences,
            searchHistoryDataStore = history,
            watchProgressRepository = watchProgress,
            watchedSeriesStateHolder = watchedSeries,
            posterOptions = mockk<PosterOptionsController>(relaxed = true),
            serverCatalog = mockk<ServerCatalog> { every { searchAddons } returns flowOf(emptyList()) },
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettingsDataStore = tmdbSettingsStore,
            mdbListRepository = mdbRepo,
            mdbListSettingsDataStore = mdbSettingsStore,
            trailerService = trailerService,
            trailerPlayerPool = trailerPlayerPool,
            backgroundTrailerController = backgroundTrailerController,
            context = mockk<Context>(relaxed = true)
        )
    }
}
