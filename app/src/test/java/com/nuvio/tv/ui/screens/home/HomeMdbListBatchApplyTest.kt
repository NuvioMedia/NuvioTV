package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MDBListRatingsResult
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * A ratings batch answers all of its titles at once. Each title used to rewrite the whole home
 * state on its own IO thread, so the compare-and-set retries grew with the square of the batch
 * size. On Android 11 that loop ran interpreted long enough to fill the JIT queue, whose tasks
 * each hold a JNI global reference, until the runtime aborted.
 *
 * Uses runBlocking and polling like the other home pipeline tests: the prefetch launches on
 * Dispatchers.IO, not on a scheduler the test can advance.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HomeMdbListBatchApplyTest {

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
    fun `ratings that resolve together reach every row in one home state update`() = runBlocking {
        val ids = (1..40).map { "tt$it" }
        val missingId = ids.last()
        val gate = CompletableDeferred<Unit>()
        val waiting = AtomicInteger()
        val repository = mockk<MDBListRepository>(relaxed = true) {
            every { isAvailable(any()) } returns true
            coEvery { getRatingsForMeta(any(), any(), any()) } coAnswers {
                waiting.incrementAndGet()
                gate.await()
                if (secondArg<String>() == missingId) {
                    null
                } else {
                    MDBListRatingsResult(MDBListRatings(imdb = 7.5), hasImdbRating = true)
                }
            }
        }
        val viewModel = newViewModel(repository)
        // The second row repeats the end of the first, as rows of one home screen often do.
        viewModel.seedRows(row(FIRST_ROW, ids), row(SECOND_ROW, ids.takeLast(10)))

        val catalogUpdates = AtomicInteger()
        val watcher = launch(Dispatchers.Unconfined) {
            viewModel._uiState
                .map { it.catalogRows }
                .distinctUntilChanged { old, new -> old === new }
                .drop(1)
                .collect { catalogUpdates.incrementAndGet() }
        }

        viewModel.onCatalogRowItemsChanged(FIRST_ROW)
        awaitCondition("every title should be waiting on the batch") { waiting.get() == ids.size }
        gate.complete(Unit)

        val rated = ids - missingId
        awaitCondition("the batch should reach the home state") {
            viewModel._uiState.value.catalogRows.all { row ->
                row.items.all { (it.mdbListRatings != null) == (it.id in rated) }
            }
        }
        watcher.cancel()

        assertTrue(
            "titles answered together should be applied together, not once per title " +
                "(${catalogUpdates.get()} updates for ${rated.size} titles)",
            catalogUpdates.get() in 1..2
        )
        for (key in listOf(FIRST_ROW, SECOND_ROW)) {
            val row = requireNotNull(viewModel.readCatalogRow(key))
            row.items.forEach { item ->
                if (item.id == missingId) {
                    assertNull(item.mdbListRatings)
                } else {
                    assertEquals(7.5, item.mdbListRatings?.imdb)
                    assertEquals(7.5f, item.imdbRating)
                }
            }
        }
        assertTrue(missingId in viewModel.mdbBatchNegativeIds)
    }

    /** Every loaded row starts its own prefetch, and their answers can share one ratings batch. */
    @Test
    fun `rows answered by the same batch keep every rating`() = runBlocking {
        val rows = (1..6).map { rowIndex -> row("row-$rowIndex", (1..12).map { "tt$rowIndex-$it" }) }
        val titles = rows.sumOf { it.second.items.size }
        val gate = CompletableDeferred<Unit>()
        val waiting = AtomicInteger()
        val repository = mockk<MDBListRepository>(relaxed = true) {
            every { isAvailable(any()) } returns true
            coEvery { getRatingsForMeta(any(), any(), any()) } coAnswers {
                waiting.incrementAndGet()
                gate.await()
                MDBListRatingsResult(MDBListRatings(tmdb = 70.0), hasImdbRating = false)
            }
        }
        val viewModel = newViewModel(repository)
        viewModel.seedRows(*rows.toTypedArray())

        val catalogUpdates = AtomicInteger()
        val watcher = launch(Dispatchers.Unconfined) {
            viewModel._uiState
                .map { it.catalogRows }
                .distinctUntilChanged { old, new -> old === new }
                .drop(1)
                .collect { catalogUpdates.incrementAndGet() }
        }

        rows.forEach { (key, _) -> viewModel.onCatalogRowItemsChanged(key) }
        awaitCondition("every title should be waiting on the batch") { waiting.get() == titles }
        gate.complete(Unit)

        awaitCondition("every row should receive its ratings") {
            viewModel._uiState.value.catalogRows.all { row -> row.items.all { it.mdbListRatings != null } }
        }
        watcher.cancel()

        assertTrue(
            "each row prefetch should apply its titles together " +
                "(${catalogUpdates.get()} updates for ${rows.size} rows)",
            catalogUpdates.get() <= rows.size
        )
        rows.forEach { (key, _) ->
            assertTrue(requireNotNull(viewModel.readCatalogRow(key)).items.all { it.mdbListRatings?.tmdb == 70.0 })
        }
    }

    private suspend fun awaitCondition(what: String, condition: () -> Boolean) {
        try {
            withTimeout(5_000) {
                while (!condition()) delay(10)
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError(what)
        }
    }

    private fun HomeViewModel.seedRows(vararg rows: Pair<String, CatalogRow>) {
        synchronized(catalogStateLock) {
            rows.forEach { (key, row) ->
                catalogsMap[key] = row
                row.items.forEach { item ->
                    catalogItemKeyIndex.getOrPut(item.id) { mutableSetOf() }.add(key)
                }
            }
        }
        _uiState.update { state -> state.copy(catalogRows = rows.map { it.second }) }
    }

    private fun row(key: String, ids: List<String>) = key to CatalogRow(
        addonId = "test.addon",
        addonName = "Test Addon",
        addonBaseUrl = "https://catalog.example",
        catalogId = key,
        catalogName = key,
        type = ContentType.MOVIE,
        items = ids.map(::item)
    )

    private fun item(id: String) = MetaPreview(
        id = id,
        type = ContentType.MOVIE,
        name = "Test Item",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )

    private fun newViewModel(mdbListRepository: MDBListRepository): HomeViewModel {
        val profileManager = mockk<com.nuvio.tv.core.profile.ProfileManager>(relaxed = true) {
            // Never ready, so the init chain parks instead of running the whole home pipeline.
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
            metaRepository = mockk(relaxed = true),
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = mockk(relaxed = true),
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = mockk(relaxed = true),
            authSessionNoticeDataStore = mockk(relaxed = true),
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            mdbListRepository = mdbListRepository,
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
        viewModel.currentMdbListSettings = MDBListSettings(enabled = true, apiKey = "key", showOnHero = true)
        created += viewModel
        return viewModel
    }

    private companion object {
        const val FIRST_ROW = "first-row"
        const val SECOND_ROW = "second-row"
    }
}
