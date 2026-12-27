package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbEnrichment
import com.nuvio.tv.core.tmdb.TmdbMetadataService
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.repository.MetaRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomePreviewMetadataRetentionTest {

    private val movieId = "tt0926084"
    private val otherMovieId = "tt39384188"
    private val unratedMovieId = "tt9999999"
    private val sourceUrl = "https://catalog.example"
    private val created = mutableListOf<HomeViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        created.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `ratings batch and late empty adjacent prefetch preserve age rating and language in both orders`() = runBlocking {
        verifyRetentionAfterRowRebuild(ratingsBeforeAdjacent = true)
        verifyRetentionAfterRowRebuild(ratingsBeforeAdjacent = false)
    }

    private suspend fun verifyRetentionAfterRowRebuild(ratingsBeforeAdjacent: Boolean) {
        val metaRepository = newMetaRepository()
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } returns
            flowOf(NetworkResult.Success(enrichedMeta(movieId, ageRating = "+10", language = "en", status = "Released")))
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(otherMovieId), eq(sourceUrl)) } returns
            flowOf(NetworkResult.Success(enrichedMeta(otherMovieId, ageRating = "+12", language = "pl", status = "Released")))

        val viewModel = newViewModel(metaRepository)
        val rawMovie = rawMovieItem(movieId)
        val rawOther = rawMovieItem(otherMovieId)
        val rowA = catalogRow("catalog-a", listOf(rawMovie, rawOther))
        val rowB = catalogRow("catalog-b", listOf(rawMovie))
        viewModel.seedRows("row-a" to rowA, "row-b" to rowB)
        viewModel.liveFocusedRowKey = rowA.stableKey()

        // 1. Focus tt0926084 and merge +10 and EN from external metadata.
        focusAndSettle(viewModel, rawMovie)
        awaitTrue("initial enrichment should populate ageRating and language") {
            val preview = viewModel.enrichedPreviews.value[movieId]
            preview?.ageRating == "+10" && preview.language == "en"
        }

        // 2. Rebuild rows directly from raw catalog data and focus row B so findCatalogItemById
        // sees a raw item first.
        synchronized(viewModel.catalogStateLock) {
            viewModel.catalogsMap["row-b"] = catalogRow("catalog-b", listOf(rawMovieItem(movieId)))
            viewModel.catalogsMap["row-a"] = catalogRow("catalog-a", listOf(rawMovieItem(movieId), rawOther))
        }
        viewModel.liveFocusedRowKey = rowB.stableKey()

        // 3. Deliver a ratings batch and a late empty adjacent-prefetch result in the chosen order.
        val newRatings = MDBListRatings(imdb = 7.7, tmdb = 7.8, tomatoes = 77.0)
        val triggerLateEmptyAdjacent: suspend () -> Unit = {
            viewModel.prefetchedExternalMetaIds.remove(movieId)
            coEvery { metaRepository.getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } returns
                flowOf(NetworkResult.Error("source sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
            viewModel.preloadAdjacentItemPipeline(rawMovieItem(movieId))
            delay(HomeViewModel.EXTERNAL_META_PREFETCH_ADJACENT_DEBOUNCE_MS + 300)
        }

        if (ratingsBeforeAdjacent) {
            viewModel.updateCatalogItemsMdbListRatingsBatch(mapOf(movieId to newRatings))
            triggerLateEmptyAdjacent()
        } else {
            triggerLateEmptyAdjacent()
            viewModel.updateCatalogItemsMdbListRatingsBatch(mapOf(movieId to newRatings))
        }

        // 4. Focus another title, then return and refocus tt0926084.
        focusAndSettle(viewModel, rawOther)
        focusAndSettle(viewModel, rawMovieItem(movieId))

        val finalPreview = viewModel.enrichedPreviews.value[movieId]
        assertEquals("+10", finalPreview?.ageRating)
        assertEquals("en", finalPreview?.language)
        assertEquals("Released", finalPreview?.status)
        assertEquals(newRatings, finalPreview?.mdbListRatings)

        val builtHero = buildCatalogItem(
            item = requireNotNull(finalPreview),
            row = rowB,
            useLandscapePosters = false,
            occurrence = 0
        ).heroPreview
        assertEquals("+10", builtHero.ageRatingText)
        assertEquals("EN", builtHero.languageText)
        assertEquals("Released", builtHero.statusText)
        assertEquals(newRatings, builtHero.mdbListRatings)
    }

    @Test
    fun `replaceCatalogRow preserves enriched age rating, language, and ratings on rebuild`() = runBlocking {
        val metaRepository = newMetaRepository()
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } returns
            flowOf(NetworkResult.Success(enrichedMeta(movieId, ageRating = "+10", language = "en", status = "Released")))

        val viewModel = newViewModel(metaRepository)
        val rowA = catalogRow("catalog-a", listOf(rawMovieItem(movieId)))
        viewModel.seedRows("row-a" to rowA)
        focusAndSettle(viewModel, rawMovieItem(movieId))
        val ratings = MDBListRatings(imdb = 7.7, tmdb = 7.8)
        viewModel.updateCatalogItemsMdbListRatingsBatch(mapOf(movieId to ratings))

        viewModel.replaceCatalogRow("row-a", catalogRow("catalog-a", listOf(rawMovieItem(movieId))))
        viewModel.replaceCatalogRow("row-b", catalogRow("catalog-b", listOf(rawMovieItem(movieId))))

        val rowAItem = viewModel.readCatalogRow("row-a")?.items?.single()
        val rowBItem = viewModel.readCatalogRow("row-b")?.items?.single()
        assertEquals("+10", rowAItem?.ageRating)
        assertEquals("en", rowAItem?.language)
        assertEquals(ratings, rowAItem?.mdbListRatings)
        assertEquals("+10", rowBItem?.ageRating)
        assertEquals("en", rowBItem?.language)
        assertEquals(ratings, rowBItem?.mdbListRatings)
    }

    @Test
    fun `evicted enriched preview recovers via bounded retry while unrated control does not refetch`() = runBlocking {
        val enrichedCalls = AtomicInteger()
        val unratedCalls = AtomicInteger()
        val metaRepository = newMetaRepository()
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } answers {
            enrichedCalls.incrementAndGet()
            flowOf(NetworkResult.Success(enrichedMeta(movieId, ageRating = "+10", language = "en", status = "Released")))
        }
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(unratedMovieId), eq(sourceUrl)) } answers {
            unratedCalls.incrementAndGet()
            flowOf(NetworkResult.Error("source sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
        }

        val viewModel = newViewModel(metaRepository)
        val row = catalogRow("catalog-a", listOf(rawMovieItem(movieId), rawMovieItem(unratedMovieId)))
        viewModel.seedRows("row-a" to row)

        focusAndSettle(viewModel, rawMovieItem(movieId))
        awaitTrue("movieId should be enriched") { viewModel.enrichedPreviews.value[movieId]?.ageRating == "+10" }
        focusAndSettle(viewModel, rawMovieItem(unratedMovieId))
        awaitTrue("unrated control should be marked prefetched") { unratedMovieId in viewModel.prefetchedExternalMetaIds }
        assertEquals(1, enrichedCalls.get())
        assertEquals(1, unratedCalls.get())

        // Simulate eviction from _enrichedPreviews and raw catalog reload while prefetchedExternalMetaIds still holds both IDs.
        viewModel._enrichedPreviews.value = emptyMap()
        synchronized(viewModel.catalogStateLock) {
            viewModel.catalogsMap["row-a"] = catalogRow("catalog-a", listOf(rawMovieItem(movieId), rawMovieItem(unratedMovieId)))
        }

        focusAndSettle(viewModel, rawMovieItem(unratedMovieId))
        assertEquals("unrated control must not refetch after eviction", 1, unratedCalls.get())
        assertNull(viewModel.enrichedPreviews.value[unratedMovieId]?.ageRating)

        focusAndSettle(viewModel, rawMovieItem(movieId))
        awaitTrue("evicted enriched preview should recover on refocus") {
            val preview = viewModel.enrichedPreviews.value[movieId]
            preview?.ageRating == "+10" && preview.language == "en"
        }
        assertEquals(2, enrichedCalls.get())

        focusAndSettle(viewModel, rawMovieItem(unratedMovieId))
        focusAndSettle(viewModel, rawMovieItem(movieId))
        assertEquals("recovered preview must stay cached without repeated fetches", 2, enrichedCalls.get())
    }

    @Test
    fun `background detail prefetch fills missing language when source addon short-circuits as sufficient`() = runBlocking {
        val metaRepository = mockk<MetaRepository>(relaxed = true) {
            coEvery { getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } returns
                flowOf(NetworkResult.Error("source sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))
            coEvery { getMetaFromAllAddons(any(), eq(movieId), isNull()) } returns
                flowOf(NetworkResult.Success(enrichedMeta(movieId, ageRating = "+10", language = "en", status = "Released")))
        }
        val viewModel = newViewModel(metaRepository)
        val catalogItemWithAge = rawMovieItem(movieId).copy(ageRating = "+10")
        viewModel.seedRows("row-a" to catalogRow("catalog-a", listOf(catalogItemWithAge)))

        focusAndSettle(viewModel, catalogItemWithAge)

        awaitTrue("background detail meta should fill missing language into Home preview") {
            val preview = viewModel.enrichedPreviews.value[movieId]
            preview?.ageRating == "+10" && preview.language == "en"
        }
        assertTrue(movieId in viewModel.enrichmentMergedIds)
    }

    @Test
    fun `TMDB details merge populates language and country and preserves existing language when TMDB omits it`() = runBlocking {
        val metaRepository = newMetaRepository()
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(movieId), eq(sourceUrl)) } returns
            flowOf(NetworkResult.Success(enrichedMeta(movieId, ageRating = "+10", language = "en", status = "Released")))
        coEvery { metaRepository.getMetaFromAllAddons(any(), eq(otherMovieId), eq(sourceUrl)) } returns
            flowOf(NetworkResult.Error("source sufficient", NetworkResult.SOURCE_SUFFICIENT_CODE))

        val tmdbService = mockk<TmdbService>(relaxed = true) {
            coEvery { ensureTmdbId(eq(movieId), any()) } returns "12444"
            coEvery { ensureTmdbId(eq(otherMovieId), any()) } returns "99999"
        }
        val tmdbMetadataService = mockk<TmdbMetadataService>(relaxed = true) {
            coEvery { fetchEnrichment(eq("12444"), any(), any()) } returns TmdbEnrichment(
                localizedTitle = null, description = null, genres = emptyList(),
                backdrop = null, logo = null, poster = null,
                directorMembers = emptyList(), writerMembers = emptyList(), castMembers = emptyList(),
                releaseInfo = null, rating = null, runtimeMinutes = 146,
                director = emptyList(), writer = emptyList(),
                productionCompanies = emptyList(), networks = emptyList(),
                ageRating = null, status = "Released", countries = null, language = null,
                collectionId = null, collectionName = null
            )
            coEvery { fetchEnrichment(eq("99999"), any(), any()) } returns TmdbEnrichment(
                localizedTitle = null, description = null, genres = emptyList(),
                backdrop = null, logo = null, poster = null,
                directorMembers = emptyList(), writerMembers = emptyList(), castMembers = emptyList(),
                releaseInfo = null, rating = null, runtimeMinutes = 110,
                director = emptyList(), writer = emptyList(),
                productionCompanies = emptyList(), networks = emptyList(),
                ageRating = "+12", status = "Released", countries = listOf("Poland"), language = "pl",
                collectionId = null, collectionName = null
            )
        }

        val viewModel = newViewModel(metaRepository, tmdbService, tmdbMetadataService)
        viewModel.currentTmdbSettings = TmdbSettings(
            enabled = true,
            modernHomeEnabled = true,
            useDetails = true
        )
        viewModel.seedRows("row-a" to catalogRow("catalog-a", listOf(rawMovieItem(movieId), rawMovieItem(otherMovieId))))

        focusAndSettle(viewModel, rawMovieItem(movieId))
        awaitTrue("external ageRating and language should survive TMDB merge") {
            val preview = viewModel.enrichedPreviews.value[movieId]
            preview?.ageRating == "+10" && preview.language == "en" && preview.runtime == "146"
        }

        focusAndSettle(viewModel, rawMovieItem(otherMovieId))
        awaitTrue("TMDB details should populate ageRating, language, and country") {
            val preview = viewModel.enrichedPreviews.value[otherMovieId]
            preview?.ageRating == "+12" && preview.language == "pl" && preview.country == "Poland"
        }
    }

    private suspend fun focusAndSettle(viewModel: HomeViewModel, item: MetaPreview) {
        viewModel.onItemFocusPipeline(item)
        delay(HomeViewModel.EXTERNAL_META_PREFETCH_FOCUS_DEBOUNCE_MS + 350)
    }

    private suspend fun awaitTrue(what: String, done: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!done()) delay(25) }
        assertTrue(what, done())
    }

    private fun newMetaRepository(): MetaRepository = mockk(relaxed = true) {
        coEvery { getMetaFromAllAddons(any(), any(), isNull()) } returns
            flowOf(NetworkResult.Error("background prefetch, not part of this test"))
    }

    private fun enrichedMeta(
        id: String,
        ageRating: String?,
        language: String?,
        status: String?
    ) = Meta(
        id = id,
        type = ContentType.MOVIE,
        name = "Movie $id",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = "Enriched description",
        releaseInfo = "2010",
        imdbRating = 7.7f,
        genres = listOf("Fantasy"),
        runtime = "146 min",
        status = status,
        director = emptyList(),
        cast = emptyList(),
        videos = emptyList(),
        country = "UK",
        awards = null,
        language = language,
        ageRating = ageRating,
        links = emptyList()
    )

    private fun rawMovieItem(id: String) = MetaPreview(
        id = id,
        type = ContentType.MOVIE,
        name = "Movie $id",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = "2010",
        imdbRating = null,
        genres = emptyList(),
        status = "Released",
        ageRating = null,
        language = null,
        sourceAddonBaseUrl = sourceUrl
    )

    private fun catalogRow(catalogId: String, items: List<MetaPreview>) = CatalogRow(
        addonId = "test.addon",
        addonName = "Test Addon",
        addonBaseUrl = sourceUrl,
        catalogId = catalogId,
        catalogName = catalogId,
        type = ContentType.MOVIE,
        items = items
    )

    private fun HomeViewModel.seedRows(vararg rows: Pair<String, CatalogRow>) {
        synchronized(catalogStateLock) {
            rows.forEach { (key, row) ->
                catalogsMap[key] = row
                row.items.forEach { item ->
                    catalogItemKeyIndex.getOrPut(item.id) { linkedSetOf() }.add(key)
                }
            }
        }
    }

    private fun newViewModel(
        metaRepository: MetaRepository,
        tmdbService: TmdbService = mockk(relaxed = true),
        tmdbMetadataService: TmdbMetadataService = mockk(relaxed = true)
    ): HomeViewModel {
        val profileManager = mockk<com.nuvio.tv.core.profile.ProfileManager>(relaxed = true) {
            every { activeProfileReady } returns MutableStateFlow(false)
            every { activeProfileId } returns MutableStateFlow(1)
        }
        val cwEnrichmentCache =
            mockk<com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache>(relaxed = true) {
                every { cacheCleared } returns MutableStateFlow(0)
            }
        val watchProgressRepository =
            mockk<com.nuvio.tv.domain.repository.WatchProgressRepository>(relaxed = true) {
                every { getAllEpisodeProgress(any()) } returns flowOf(emptyMap())
            }
        val viewModel = HomeViewModel(
            episodeShuffleStore = mockk(relaxed = true),
            episodeShuffle = com.nuvio.tv.domain.model.EpisodeShuffle(),
            appContext = mockk(relaxed = true),
            addonRepository = mockk(relaxed = true),
            startupSyncService = mockk(relaxed = true),
            catalogRepository = mockk(relaxed = true),
            watchProgressRepository = watchProgressRepository,
            libraryRepository = mockk(relaxed = true),
            metaRepository = metaRepository,
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = mockk(relaxed = true),
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = mockk(relaxed = true),
            authSessionNoticeDataStore = mockk(relaxed = true),
            tmdbService = tmdbService,
            tmdbMetadataService = tmdbMetadataService,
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
            calendarRepository = mockk(relaxed = true) {
                every { premieres } returns flowOf(emptyList())
                every { premiereRefreshIds } returns flowOf(emptySet())
            },
            trailerPlayerPool = mockk(relaxed = true),
            backgroundTrailerController = mockk(relaxed = true)
        )
        viewModel.startupGracePeriodActive = false
        viewModel.externalMetaPrefetchEnabled = true
        viewModel.currentTmdbSettings = TmdbSettings(enabled = false)
        created += viewModel
        return viewModel
    }
}
