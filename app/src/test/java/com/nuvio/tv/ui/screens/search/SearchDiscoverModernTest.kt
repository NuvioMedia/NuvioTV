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
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MDBListRatingsResult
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
import io.mockk.coVerify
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `ensureSearchLayoutLoaded observes selectedLayout and classicFocusGradientEnabled`() = runTest(mainDispatcher) {
        val layoutFlow = MutableStateFlow(HomeLayout.GRID)
        val gradientFlow = MutableStateFlow(true)
        val layoutPrefs = mockLayoutPreferences().also { prefs ->
            every { prefs.selectedLayout } returns layoutFlow
            every { prefs.classicFocusGradientEnabled } returns gradientFlow
        }
        val viewModel = newViewModel(layoutPreferences = layoutPrefs)

        viewModel.ensureSearchLayoutLoaded()
        runCurrent()

        assertEquals(HomeLayout.GRID, viewModel.uiState.value.homeLayout)
        assertEquals(HomeLayout.GRID, viewModel.uiState.value.searchLayout)
        assertTrue(viewModel.uiState.value.classicFocusGradientEnabled)
        assertTrue(viewModel.uiState.value.searchClassicFocusGradientEnabled)

        layoutFlow.value = HomeLayout.CLASSIC
        runCurrent()
        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.homeLayout)
        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.searchLayout)
    }

    @Test
    fun `search per-layout toggles follow home when followHome is true and decouple when false`() = runTest(mainDispatcher) {
        val followHomeFlow = MutableStateFlow(true)
        val homeFullScreenFlow = MutableStateFlow(false)
        val searchFullScreenFlow = MutableStateFlow(true)
        val homeGradientFlow = MutableStateFlow(false)
        val searchGradientFlow = MutableStateFlow(true)
        val layoutPrefs = mockLayoutPreferences().also { prefs ->
            every { prefs.searchLayoutFollowHome } returns followHomeFlow
            every { prefs.modernHeroFullScreenBackdropEnabled } returns homeFullScreenFlow
            every { prefs.searchModernHeroFullScreenBackdropEnabled } returns searchFullScreenFlow
            every { prefs.classicFocusGradientEnabled } returns homeGradientFlow
            every { prefs.searchClassicFocusGradientEnabled } returns searchGradientFlow
        }
        val viewModel = newViewModel(layoutPreferences = layoutPrefs)

        viewModel.ensureSearchLayoutLoaded()
        advanceTimeBy(200)
        runCurrent()

        assertFalse(viewModel.uiState.value.modernHeroFullScreenBackdropEnabled)
        assertFalse(viewModel.uiState.value.searchModernHeroFullScreenBackdropEnabled)
        assertFalse(viewModel.uiState.value.classicFocusGradientEnabled)
        assertFalse(viewModel.uiState.value.searchClassicFocusGradientEnabled)

        followHomeFlow.value = false
        advanceTimeBy(200)
        runCurrent()

        assertFalse(viewModel.uiState.value.modernHeroFullScreenBackdropEnabled)
        assertTrue(viewModel.uiState.value.searchModernHeroFullScreenBackdropEnabled)
        assertFalse(viewModel.uiState.value.classicFocusGradientEnabled)
        assertTrue(viewModel.uiState.value.searchClassicFocusGradientEnabled)
    }

    @Test
    fun `discoverLayout and discover per-layout toggles follow home when true and decouple when false`() = runTest(mainDispatcher) {
        val homeLayoutFlow = MutableStateFlow(HomeLayout.GRID)
        val discoverFollowHomeFlow = MutableStateFlow(true)
        val discoverLayoutFlow = MutableStateFlow(HomeLayout.CLASSIC)
        val homeFullScreenFlow = MutableStateFlow(false)
        val discoverFullScreenFlow = MutableStateFlow(true)
        val homeGradientFlow = MutableStateFlow(false)
        val discoverGradientFlow = MutableStateFlow(true)
        val layoutPrefs = mockLayoutPreferences().also { prefs ->
            every { prefs.selectedLayout } returns homeLayoutFlow
            every { prefs.discoverLayoutFollowHome } returns discoverFollowHomeFlow
            every { prefs.discoverLayout } returns discoverLayoutFlow
            every { prefs.modernHeroFullScreenBackdropEnabled } returns homeFullScreenFlow
            every { prefs.discoverModernHeroFullScreenBackdropEnabled } returns discoverFullScreenFlow
            every { prefs.classicFocusGradientEnabled } returns homeGradientFlow
            every { prefs.discoverClassicFocusGradientEnabled } returns discoverGradientFlow
        }
        val viewModel = newViewModel(layoutPreferences = layoutPrefs)

        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        runCurrent()

        assertEquals(HomeLayout.GRID, viewModel.uiState.value.discoverLayout)
        assertFalse(viewModel.uiState.value.discoverModernHeroFullScreenBackdropEnabled)
        assertFalse(viewModel.uiState.value.discoverClassicFocusGradientEnabled)

        discoverFollowHomeFlow.value = false
        advanceTimeBy(200)
        runCurrent()

        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.discoverLayout)
        assertTrue(viewModel.uiState.value.discoverModernHeroFullScreenBackdropEnabled)
        assertTrue(viewModel.uiState.value.discoverClassicFocusGradientEnabled)

        discoverFollowHomeFlow.value = true
        runCurrent()
        assertEquals(HomeLayout.GRID, viewModel.uiState.value.discoverLayout)
        assertFalse(viewModel.uiState.value.discoverModernHeroFullScreenBackdropEnabled)
    }

    @Test
    fun `discover enrichment respects discoverLayout independently and patches discoverResults`() = runTest(mainDispatcher) {
        val layoutPrefs = mockLayoutPreferences(
            selectedLayout = HomeLayout.MODERN,
            searchLayoutFollowHome = false,
            searchLayout = HomeLayout.MODERN,
            discoverLayoutFollowHome = false,
            discoverLayout = HomeLayout.CLASSIC
        )
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        coEvery { tmdbService.ensureTmdbId("tt3334445", "movie") } returns "777"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "777", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Discover Classic Arricchito",
            description = "Descrizione Discover Classic",
            genres = listOf("Adventure"),
            backdrop = "https://img.test/discover_c_backdrop.jpg",
            logo = "https://img.test/discover_c_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2024",
            rating = null,
            runtimeMinutes = 120,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = null,
            status = null,
            countries = null,
            language = null,
            collectionId = null,
            collectionName = null
        )

        val viewModel = newViewModel(
            layoutPreferences = layoutPrefs,
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = false, language = "it")
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        runCurrent()

        assertTrue(viewModel.uiState.value.heroEnrichmentEnabled)
        assertFalse(viewModel.uiState.value.searchHeroEnrichmentEnabled)

        val discoverItem = MetaPreview(
            id = "tt3334445",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Original Discover",
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList()
        )
        viewModel._uiState.update { it.copy(discoverResults = listOf(discoverItem)) }

        viewModel.onDiscoverItemFocus(discoverItem)
        advanceTimeBy(300)
        runCurrent()
        viewModel.enrichedPreviews.first { "tt3334445" in it }
        coVerify(exactly = 1) { tmdbService.ensureTmdbId("tt3334445", "movie") }
        assertEquals(
            "Descrizione Discover Classic",
            viewModel.uiState.value.discoverResults.first().description
        )
        assertEquals(
            "https://img.test/discover_c_backdrop.jpg",
            viewModel.uiState.value.discoverResults.first().background
        )
    }

    @Test
    fun `searchLayout follows custom searchLayout when followHome is false without altering discover`() = runTest(mainDispatcher) {
        val homeLayoutFlow = MutableStateFlow(HomeLayout.MODERN)
        val followHomeFlow = MutableStateFlow(false)
        val searchLayoutFlow = MutableStateFlow(HomeLayout.CLASSIC)
        val layoutPrefs = mockLayoutPreferences().also { prefs ->
            every { prefs.selectedLayout } returns homeLayoutFlow
            every { prefs.searchLayoutFollowHome } returns followHomeFlow
            every { prefs.searchLayout } returns searchLayoutFlow
        }
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        coEvery { tmdbService.ensureTmdbId("tt1112223", "movie") } returns "555"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "555", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Search Solo Classic",
            description = "Descrizione search classic",
            genres = listOf("Drama"),
            backdrop = "https://img.test/search_c_backdrop.jpg",
            logo = "https://img.test/search_c_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2024",
            rating = null,
            runtimeMinutes = 110,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = null,
            status = null,
            countries = null,
            language = null,
            collectionId = null,
            collectionName = null
        )

        val viewModel = newViewModel(
            layoutPreferences = layoutPrefs,
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = false, language = "it")
        )
        viewModel.ensureSearchLayoutLoaded()
        advanceTimeBy(200)
        runCurrent()

        assertEquals(HomeLayout.MODERN, viewModel.uiState.value.homeLayout)
        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.searchLayout)
        assertFalse(viewModel.uiState.value.heroEnrichmentEnabled)
        assertTrue(viewModel.uiState.value.searchHeroEnrichmentEnabled)

        val discoverItem = MetaPreview(
            id = "tt9990001",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Discover Item",
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList()
        )
        val searchItem = MetaPreview(
            id = "tt1112223",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Search Item",
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList()
        )
        viewModel._uiState.update { state ->
            state.copy(
                discoverResults = listOf(discoverItem),
                catalogRows = listOf(
                    CatalogRow(
                        addonId = "cinemeta",
                        addonName = "Cinemeta",
                        addonBaseUrl = "https://cinemeta.test",
                        catalogId = "top",
                        catalogName = "Movies",
                        type = ContentType.MOVIE,
                        items = listOf(searchItem)
                    )
                )
            )
        }

        viewModel.onDiscoverItemFocus(discoverItem)
        advanceTimeBy(300)
        runCurrent()
        coVerify(exactly = 0) { tmdbService.ensureTmdbId("tt9990001", "movie") }

        viewModel.onSearchItemFocus(searchItem)
        advanceTimeBy(300)
        runCurrent()
        viewModel.enrichedPreviews.first { "tt1112223" in it }
        coVerify(exactly = 1) { tmdbService.ensureTmdbId("tt1112223", "movie") }
        assertEquals("Search Solo Classic", viewModel.enrichedPreviews.value["tt1112223"]?.name)
        assertEquals("Descrizione search classic", viewModel.uiState.value.catalogRows.first().items.first().description)

        followHomeFlow.value = true
        runCurrent()
        assertEquals(HomeLayout.MODERN, viewModel.uiState.value.searchLayout)
        assertFalse(viewModel.uiState.value.searchHeroEnrichmentEnabled)
    }

    @Test
    fun `searchHeroEnrichmentEnabled respects MODERN searchLayout even when homeLayout is CLASSIC`() = runTest(mainDispatcher) {
        val layoutPrefs = mockLayoutPreferences(
            selectedLayout = HomeLayout.CLASSIC,
            searchLayoutFollowHome = false,
            searchLayout = HomeLayout.MODERN
        )
        val viewModel = newViewModel(
            layoutPreferences = layoutPrefs,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = false)
        )

        viewModel.ensureSearchLayoutLoaded()
        runCurrent()

        assertEquals(HomeLayout.CLASSIC, viewModel.uiState.value.homeLayout)
        assertEquals(HomeLayout.MODERN, viewModel.uiState.value.searchLayout)
        assertTrue(viewModel.uiState.value.heroEnrichmentEnabled)
        assertFalse(viewModel.uiState.value.searchHeroEnrichmentEnabled)
    }

    @Test
    fun `onDiscoverItemFocus enriches catalogRows search item and resolves catalog lookup`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        coEvery { tmdbService.ensureTmdbId("tt7654321", "series") } returns "99"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "99", contentType = ContentType.SERIES, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Serie Search Arricchita",
            description = "Trama da ricerca",
            genres = listOf("Drama"),
            backdrop = "https://img.test/search_backdrop.jpg",
            logo = "https://img.test/search_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2025",
            rating = null,
            runtimeMinutes = 45,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = null,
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
        viewModel.ensureSearchLayoutLoaded()
        advanceTimeBy(200)

        val searchItem = MetaPreview(
            id = "tt7654321",
            type = ContentType.SERIES,
            rawType = "series",
            name = "Original Search Series",
            poster = "https://img.test/search_poster.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2025",
            imdbRating = 8.1f,
            genres = emptyList(),
            trailerYtIds = listOf("ytSearch123")
        )
        viewModel._uiState.update { state ->
            state.copy(
                catalogRows = listOf(
                    CatalogRow(
                        addonId = "cinemeta",
                        addonName = "Cinemeta",
                        addonBaseUrl = "https://cinemeta.test",
                        catalogId = "top",
                        catalogName = "Series",
                        type = ContentType.SERIES,
                        items = listOf(searchItem)
                    )
                )
            )
        }

        viewModel.onDiscoverItemFocus(searchItem)
        advanceTimeBy(300)
        runCurrent()
        val enrichedMap = viewModel.enrichedPreviews.first { "tt7654321" in it }
        viewModel.enrichingItemId.first { it == null }

        val enriched = enrichedMap["tt7654321"]
        assertEquals("Serie Search Arricchita", enriched?.name)
        assertEquals("https://img.test/search_backdrop.jpg", enriched?.background)
        assertEquals("https://img.test/search_logo.png", enriched?.logo)
    }

    @Test
    fun `onDiscoverItemFocus enriches search item in CLASSIC layout even when modernHomeEnabled is false and syncs catalogRows`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        coEvery { tmdbService.ensureTmdbId("tt1112223", "movie") } returns "555"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "555", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Titolo Localizzato Classic",
            description = "Descrizione completa Classic",
            genres = listOf("Thriller", "Sci-Fi"),
            backdrop = "https://img.test/classic_backdrop.jpg",
            logo = "https://img.test/classic_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2024",
            rating = null,
            runtimeMinutes = 115,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = "VM14",
            status = "Released",
            countries = null,
            language = null,
            collectionId = null,
            collectionName = null
        )

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(selectedLayout = HomeLayout.CLASSIC),
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = false, language = "it")
        )
        viewModel.ensureSearchLayoutLoaded()
        advanceTimeBy(200)
        runCurrent()

        val searchItem = MetaPreview(
            id = "tt1112223",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Original Classic Title",
            poster = "https://img.test/classic_poster.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList()
        )
        viewModel._uiState.update { state ->
            state.copy(
                catalogRows = listOf(
                    CatalogRow(
                        addonId = "cinemeta",
                        addonName = "Cinemeta",
                        addonBaseUrl = "https://cinemeta.test",
                        catalogId = "top",
                        catalogName = "Movies",
                        type = ContentType.MOVIE,
                        items = listOf(searchItem)
                    )
                )
            )
        }

        viewModel.onDiscoverItemFocus(searchItem)
        advanceTimeBy(300)
        runCurrent()
        viewModel.enrichedPreviews.first { "tt1112223" in it }
        viewModel.enrichingItemId.first { it == null }

        val updatedRowItem = viewModel.uiState.value.catalogRows.first().items.first()
        assertEquals("Descrizione completa Classic", updatedRowItem.description)
        assertEquals("https://img.test/classic_backdrop.jpg", updatedRowItem.background)
        assertEquals("https://img.test/classic_logo.png", updatedRowItem.logo)
        assertEquals(listOf("Thriller", "Sci-Fi"), updatedRowItem.genres)
        assertEquals("115", updatedRowItem.runtime)
        assertEquals("VM14", updatedRowItem.ageRating)
        assertTrue(viewModel.uiState.value.heroEnrichmentEnabled)
    }

    @Test
    fun `onDiscoverItemFocus fetches external meta without sourceAddonBaseUrl when search catalog item lacks description`() = runTest(mainDispatcher) {
        val metaRepo = mockk<MetaRepository>(relaxed = true)
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt4445556", "https://cinemeta.test")
        } returns flowOf(NetworkResult.Error("Source addon sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt4445556", null)
        } returns flowOf(
            NetworkResult.Success(
                com.nuvio.tv.domain.model.Meta(
                    id = "tt4445556",
                    type = ContentType.MOVIE,
                    name = "Sparse Search Movie",
                    poster = "https://img.test/sparse_poster.jpg",
                    posterShape = PosterShape.POSTER,
                    background = "https://img.test/sparse_backdrop.jpg",
                    logo = "https://img.test/sparse_logo.png",
                    description = "Descrizione da meta endpoint",
                    releaseInfo = "2023",
                    imdbRating = 8.4f,
                    genres = listOf("Action"),
                    runtime = "105 min",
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

        val layoutFlow = MutableStateFlow(HomeLayout.MODERN)
        val layoutPrefs = mockLayoutPreferences(
            selectedLayout = HomeLayout.MODERN,
            preferExternalMetaAddonDetail = true
        ).also { prefs ->
            every { prefs.selectedLayout } returns layoutFlow
        }

        val viewModel = newViewModel(
            layoutPreferences = layoutPrefs,
            metaRepository = metaRepo,
            tmdbSettings = TmdbSettings(enabled = false, modernHomeEnabled = false)
        )
        viewModel.ensureSearchLayoutLoaded()
        advanceTimeBy(200)
        runCurrent()

        val sparseItem = MetaPreview(
            id = "tt4445556",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Sparse Search Movie",
            poster = "https://img.test/sparse_poster.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2023",
            imdbRating = null,
            genres = emptyList(),
            sourceAddonBaseUrl = "https://cinemeta.test"
        )
        viewModel._uiState.update { state ->
            state.copy(
                catalogRows = listOf(
                    CatalogRow(
                        addonId = "cinemeta",
                        addonName = "Cinemeta",
                        addonBaseUrl = "https://cinemeta.test",
                        catalogId = "top",
                        catalogName = "Movies",
                        type = ContentType.MOVIE,
                        items = listOf(sparseItem)
                    )
                )
            )
        }

        viewModel.onDiscoverItemFocus(sparseItem)
        advanceTimeBy(300)
        runCurrent()
        val enrichedMap = viewModel.enrichedPreviews.first { "tt4445556" in it }
        viewModel.enrichingItemId.first { it == null }

        val enriched = enrichedMap["tt4445556"]
        assertEquals("Descrizione da meta endpoint", enriched?.description)
        assertEquals("https://img.test/sparse_backdrop.jpg", enriched?.background)
        assertEquals("https://img.test/sparse_logo.png", enriched?.logo)
        assertEquals(8.4f, enriched?.imdbRating)

        layoutFlow.value = HomeLayout.CLASSIC
        runCurrent()
        val classicItem = viewModel.uiState.value.catalogRows.first().items.first()
        assertEquals("Descrizione da meta endpoint", classicItem.description)
        assertEquals("https://img.test/sparse_backdrop.jpg", classicItem.background)
        assertEquals("https://img.test/sparse_logo.png", classicItem.logo)
    }

    @Test
    fun `resetSearchSession clears query results suggestions and saved focus`() = runTest(mainDispatcher) {
        val viewModel = newViewModel(layoutPreferences = mockLayoutPreferences())
        viewModel.savedFocusRowKey = "cinemeta_movie_top"
        viewModel.savedFocusItemIndex = 3
        viewModel.savedRowScrollPositions = mapOf("cinemeta_movie_top" to (1 to 24))
        viewModel.savedVerticalRowScrollIndex = 2
        viewModel.savedVerticalRowScrollOffset = 40
        viewModel.hasSavedSearchFocus = true
        viewModel._uiState.update {
            it.copy(
                query = "batman",
                submittedQuery = "batman",
                suggestions = listOf("Batman Begins"),
                isSearching = true,
                error = "network",
                catalogRows = listOf(
                    CatalogRow(
                        addonId = "cinemeta",
                        addonName = "Cinemeta",
                        addonBaseUrl = "https://cinemeta.test",
                        catalogId = "top",
                        catalogName = "Movies",
                        type = ContentType.MOVIE,
                        items = emptyList()
                    )
                )
            )
        }

        viewModel.resetSearchSession()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("", state.query)
        assertEquals("", state.submittedQuery)
        assertEquals(emptyList<String>(), state.suggestions)
        assertEquals(emptyList<CatalogRow>(), state.catalogRows)
        assertEquals(false, state.isSearching)
        assertNull(state.error)
        assertNull(viewModel.savedFocusRowKey)
        assertEquals(-1, viewModel.savedFocusItemIndex)
        assertEquals(emptyMap<String, Pair<Int, Int>>(), viewModel.savedRowScrollPositions)
        assertEquals(0, viewModel.savedVerticalRowScrollIndex)
        assertEquals(0, viewModel.savedVerticalRowScrollOffset)
        assertEquals(false, viewModel.hasSavedSearchFocus)

        assertEquals(0, viewModel.openSearchBarTrigger.value)
        viewModel.requestResetAndOpenSearchBar()
        advanceUntilIdle()
        assertEquals(1, viewModel.openSearchBarTrigger.value)
    }

    @Test
    fun `onDiscoverItemFocus publishes external meta tmdb enrichment and mdblist ratings in a single emission`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        val metaRepo = mockk<MetaRepository>(relaxed = true)
        val mdbRepo = mockk<MDBListRepository>(relaxed = true)
        every { mdbRepo.isAvailable(any()) } returns true
        coEvery { mdbRepo.cachedRatingsForMeta(any(), any(), any(), any()) } returns null
        coEvery { mdbRepo.getRatingsForMeta(any(), "tt8889991", "movie") } returns MDBListRatingsResult(
            ratings = MDBListRatings(imdb = 8.6, tomatoes = 92.0),
            hasImdbRating = true
        )
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt8889991", "https://cinemeta.test")
        } returns flowOf(NetworkResult.Error("Source addon sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
        every {
            metaRepo.getMetaFromAllAddons("movie", "tt8889991", null)
        } returns flowOf(
            NetworkResult.Success(
                com.nuvio.tv.domain.model.Meta(
                    id = "tt8889991",
                    type = ContentType.MOVIE,
                    name = "External Name",
                    poster = "https://img.test/p.jpg",
                    posterShape = PosterShape.POSTER,
                    background = "https://img.test/ext_bg.jpg",
                    logo = "https://img.test/ext_logo.png",
                    description = "External description",
                    releaseInfo = "2024",
                    imdbRating = 7.9f,
                    genres = listOf("Drama"),
                    runtime = "110 min",
                    director = emptyList(),
                    cast = emptyList(),
                    videos = emptyList(),
                    country = "IT",
                    awards = null,
                    language = "it",
                    links = emptyList()
                )
            )
        )
        coEvery { tmdbService.ensureTmdbId("tt8889991", "movie") } returns "888"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "888", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "TMDB Titolo",
            description = "TMDB Descrizione",
            genres = listOf("Sci-Fi"),
            backdrop = "https://img.test/tmdb_bg.jpg",
            logo = "https://img.test/tmdb_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2024",
            rating = null,
            runtimeMinutes = 122,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = "PG-13",
            status = "Released",
            countries = null,
            language = null,
            collectionId = null,
            collectionName = null
        )

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(preferExternalMetaAddonDetail = true),
            metaRepository = metaRepo,
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = true, language = "it"),
            mdbListSettings = MDBListSettings(enabled = true, showOnHero = true),
            mdbListRepository = mdbRepo
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        runCurrent()

        val emissions = mutableListOf<Map<String, MetaPreview>>()
        val collectorJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.enrichedPreviews.collect { map ->
                if (map.isNotEmpty()) emissions.add(map)
            }
        }

        val item = MetaPreview(
            id = "tt8889991",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Original Title",
            poster = "https://img.test/p.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2024",
            imdbRating = null,
            genres = emptyList(),
            sourceAddonBaseUrl = "https://cinemeta.test"
        )
        viewModel._uiState.update { it.copy(discoverResults = listOf(item)) }
        viewModel.onDiscoverItemFocus(item)
        advanceTimeBy(300)
        runCurrent()
        viewModel.enrichedPreviews.first { "tt8889991" in it }
        viewModel.enrichingItemId.first { it == null }
        runCurrent()
        collectorJob.cancel()

        assertEquals(1, emissions.size)
        val merged = emissions.single()["tt8889991"]
        assertEquals("TMDB Titolo", merged?.name)
        assertEquals("TMDB Descrizione", merged?.description)
        assertEquals("https://img.test/tmdb_logo.png", merged?.logo)
        assertEquals("IT", merged?.country)
        assertEquals(92.0, merged?.mdbListRatings?.tomatoes)
        assertEquals(8.6f, merged?.imdbRating)
    }

    @Test
    fun `preloadAdjacentDiscoverItem warms full hero enrichment including mdblist before focus`() = runTest(mainDispatcher) {
        val tmdbService = mockk<TmdbService>()
        val tmdbMetadataService = mockk<TmdbMetadataService>()
        val mdbRepo = mockk<MDBListRepository>(relaxed = true)
        every { mdbRepo.isAvailable(any()) } returns true
        coEvery { mdbRepo.cachedRatingsForMeta(any(), any(), any(), any()) } returns null
        coEvery { mdbRepo.getRatingsForMeta(any(), "tt8889992", "movie") } returns MDBListRatingsResult(
            ratings = MDBListRatings(imdb = 7.8),
            hasImdbRating = true
        )
        coEvery { tmdbService.ensureTmdbId("tt8889992", "movie") } returns "889"
        coEvery {
            tmdbMetadataService.fetchEnrichment(tmdbId = "889", contentType = ContentType.MOVIE, language = "it")
        } returns TmdbEnrichment(
            localizedTitle = "Adjacent Title",
            description = "Adjacent Description",
            genres = listOf("Action"),
            backdrop = "https://img.test/adj_bg.jpg",
            logo = "https://img.test/adj_logo.png",
            poster = null,
            directorMembers = emptyList(),
            writerMembers = emptyList(),
            castMembers = emptyList(),
            releaseInfo = "2025",
            rating = null,
            runtimeMinutes = 100,
            director = emptyList(),
            writer = emptyList(),
            productionCompanies = emptyList(),
            networks = emptyList(),
            ageRating = null,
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
            tmdbSettings = TmdbSettings(enabled = true, modernHomeEnabled = true, language = "it"),
            mdbListSettings = MDBListSettings(enabled = true, showOnHero = true),
            mdbListRepository = mdbRepo
        )
        viewModel.ensureDiscoverModernLoaded()
        advanceTimeBy(200)
        runCurrent()

        val adjacentItem = MetaPreview(
            id = "tt8889992",
            type = ContentType.MOVIE,
            rawType = "movie",
            name = "Raw Adjacent",
            poster = "https://img.test/adj_p.jpg",
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = "2025",
            imdbRating = null,
            genres = emptyList()
        )
        viewModel._uiState.update { it.copy(discoverResults = listOf(adjacentItem)) }

        viewModel.preloadAdjacentDiscoverItem(adjacentItem)
        advanceTimeBy(200)
        advanceUntilIdle()

        val cached = viewModel.enrichedPreviews.first { "tt8889992" in it }["tt8889992"]
        assertEquals("Adjacent Description", cached?.description)
        assertEquals("https://img.test/adj_logo.png", cached?.logo)
        assertEquals(7.8, cached?.mdbListRatings?.imdb)

        viewModel.onDiscoverItemFocus(adjacentItem)
        advanceUntilIdle()
        assertNull(viewModel.enrichingItemId.value)
        coVerify(exactly = 1) { tmdbService.ensureTmdbId("tt8889992", "movie") }
    }

    @Test
    fun `ensureDiscoverLoaded restores persisted catalog and saves catalog and type switches`() = runTest(mainDispatcher) {
        val addon = Addon(
            id = "cinemeta",
            name = "Cinemeta",
            version = "1",
            description = null,
            logo = null,
            baseUrl = "https://cinemeta.test",
            catalogs = listOf(
                CatalogDescriptor(type = ContentType.MOVIE, id = "top", name = "Popular Movies"),
                CatalogDescriptor(type = ContentType.SERIES, id = "popular", name = "Popular Series")
            ),
            types = listOf(ContentType.MOVIE, ContentType.SERIES),
            resources = emptyList()
        )
        val discoverStore = mockk<DiscoverSelectionDataStore>(relaxed = true)
        coEvery { discoverStore.getSelectedCatalogKey() } returns "cinemeta_series_popular"

        val viewModel = newViewModel(
            layoutPreferences = mockLayoutPreferences(),
            installedAddonsFlow = flowOf(listOf(addon)),
            discoverSelectionDataStore = discoverStore
        )

        viewModel.ensureDiscoverModernLoaded()
        advanceUntilIdle()

        assertEquals("cinemeta_series_popular", viewModel.uiState.value.selectedDiscoverCatalogKey)
        assertEquals("series", viewModel.uiState.value.selectedDiscoverType)

        viewModel.onEvent(SearchEvent.SelectDiscoverCatalog("cinemeta_movie_top"))
        advanceUntilIdle()
        coVerify { discoverStore.setSelectedCatalogKey("cinemeta_movie_top") }

        viewModel.onEvent(SearchEvent.SelectDiscoverType("series"))
        advanceUntilIdle()
        coVerify { discoverStore.setSelectedCatalogKey("cinemeta_series_popular") }
    }

    private fun mockLayoutPreferences(
        selectedLayout: HomeLayout = HomeLayout.MODERN,
        searchLayoutFollowHome: Boolean = true,
        searchLayout: HomeLayout = selectedLayout,
        discoverLayoutFollowHome: Boolean = true,
        discoverLayout: HomeLayout = selectedLayout,
        classicFocusGradient: Boolean = false,
        searchClassicFocusGradient: Boolean = classicFocusGradient,
        discoverClassicFocusGradient: Boolean = classicFocusGradient,
        trailerEnabled: Boolean = false,
        trailerMuted: Boolean = true,
        target: FocusedPosterTrailerPlaybackTarget = FocusedPosterTrailerPlaybackTarget.HERO_MEDIA,
        landscapePosters: Boolean = false,
        modernLabels: Boolean = false,
        fullScreenHero: Boolean = false,
        searchFullScreenHero: Boolean = fullScreenHero,
        discoverFullScreenHero: Boolean = fullScreenHero,
        continueInDetails: Boolean = false,
        preferExternalMetaAddonDetail: Boolean = false
    ): LayoutPreferenceDataStore {
        val prefs = mockk<LayoutPreferenceDataStore>()
        every { prefs.selectedLayout } returns flowOf(selectedLayout)
        every { prefs.searchLayoutFollowHome } returns flowOf(searchLayoutFollowHome)
        every { prefs.searchLayout } returns flowOf(searchLayout)
        every { prefs.discoverLayoutFollowHome } returns flowOf(discoverLayoutFollowHome)
        every { prefs.discoverLayout } returns flowOf(discoverLayout)
        every { prefs.classicFocusGradientEnabled } returns flowOf(classicFocusGradient)
        every { prefs.searchClassicFocusGradientEnabled } returns flowOf(searchClassicFocusGradient)
        every { prefs.discoverClassicFocusGradientEnabled } returns flowOf(discoverClassicFocusGradient)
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
        every { prefs.searchModernHeroFullScreenBackdropEnabled } returns flowOf(searchFullScreenHero)
        every { prefs.discoverModernHeroFullScreenBackdropEnabled } returns flowOf(discoverFullScreenHero)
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
        discoverSelectionDataStore: DiscoverSelectionDataStore = mockk(relaxed = true),
        metaRepository: MetaRepository? = null,
        tmdbService: TmdbService = mockk(relaxed = true),
        tmdbMetadataService: TmdbMetadataService = mockk(relaxed = true),
        tmdbSettings: TmdbSettings = TmdbSettings(),
        mdbListSettings: MDBListSettings = MDBListSettings(),
        mdbListRepository: MDBListRepository? = null,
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
        val mdbRepo = mdbListRepository ?: mockk<MDBListRepository>(relaxed = true).also {
            every { it.isAvailable(any()) } returns mdbListSettings.enabled
        }

        return SearchViewModel(
            addonRepository = addonRepo,
            catalogRepository = catalogRepo,
            metaRepository = resolvedMetaRepo,
            discoverSelectionDataStore = discoverSelectionDataStore,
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
