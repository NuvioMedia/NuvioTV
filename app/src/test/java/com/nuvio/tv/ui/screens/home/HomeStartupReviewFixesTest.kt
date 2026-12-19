package com.nuvio.tv.ui.screens.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.calendar.CalendarRepository
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.MetaPreviewEnricher
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.EpisodeShuffleProfile
import com.nuvio.tv.data.local.EpisodeShuffleStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.EpisodeShuffle
import com.nuvio.tv.domain.model.EpisodeShuffleSettings
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MDBListRatingsResult
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.model.stableKey
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

private typealias CatalogGates = Map<String, CompletableDeferred<NetworkResult<CatalogRow>>>

/**
 * Cold-start catalog pipeline of [HomeViewModel]: the startup flush hold, throttled row
 * publishing, readiness ordering, lazy re-queueing of discarded loads, and the per-profile state
 * a profile switch has to rebuild. Catalog updates compute on the test dispatcher, so every
 * timing below is virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeStartupReviewFixesTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val created = mutableListOf<HomeViewModel>()

    @After
    fun tearDown() = runBlocking {
        cancelViewModels()
    }

    // region Startup flush hold and throttled publishing

    @Test
    fun `startup hold releases 250ms after the first row, then rows publish progressively and the last one flushes`() =
        runHomeTest {
            val gates = catalogGates("cat1", "cat2", "cat3", "cat4")
            val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
            viewModel.startCatalogLoad(HomeLayout.MODERN, gates.keys)

            // cat1 at t = 0 opens the window; cat2 at t = 100 must not restart it.
            arrive(gates, "cat1")
            advance(100)
            arrive(gates, "cat2")
            advance(149)
            assertEquals(emptyList<String>(), viewModel.visibleCatalogIds())

            // t = 250: released without waiting for the 800ms deadline or the slower catalogs.
            advance(1)
            assertEquals(listOf("cat1", "cat2"), viewModel.visibleCatalogIds())
            assertNull("The release must cancel the 800ms deadline", viewModel.startupFlushDeadlineJob)

            // Once released, a row arriving while cat4 is still loading publishes on its own.
            advance(150)
            arrive(gates, "cat3")
            advance(199)
            assertEquals(listOf("cat1", "cat2"), viewModel.visibleCatalogIds())
            advance(1)
            assertEquals(listOf("cat1", "cat2", "cat3"), viewModel.visibleCatalogIds())

            arrive(gates, "cat4")
            advance(80)
            assertEquals(listOf("cat1", "cat2", "cat3", "cat4"), viewModel.visibleCatalogIds())
        }

    @Test
    fun `startup hold is capped by the 800ms safety deadline when the first row arrives late`() = runHomeTest {
        val gates = catalogGates("cat1", "cat2")
        val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
        viewModel.startCatalogLoad(HomeLayout.MODERN, gates.keys)

        // cat1 at t = 700: its own 250ms window would only end at t = 950.
        advance(700)
        arrive(gates, "cat1")
        advance(99)
        assertEquals(emptyList<String>(), viewModel.visibleCatalogIds())
        advance(1)
        assertEquals(listOf("cat1"), viewModel.visibleCatalogIds())
    }

    @Test
    fun `Grid never holds startup and later rows neither postpone the first render nor a queued update`() =
        runHomeTest {
            val gates = catalogGates("cat1", "cat2", "cat3", "cat4", "cat5")
            val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
            viewModel.startCatalogLoad(HomeLayout.GRID, gates.keys)
            assertFalse(viewModel.startupFlushHold)

            // cat1 at t = 80 replaces the queued 250ms placeholder pass with a 150ms first render (t = 230).
            advance(80)
            arrive(gates, "cat1")
            // cat2 at t = 160 must not restart that timer.
            advance(80)
            arrive(gates, "cat2")
            advance(69)
            assertEquals(emptyList<String>(), viewModel.visibleCatalogIds())
            advance(1)
            assertEquals(listOf("cat1", "cat2"), viewModel.visibleCatalogIds())

            // cat3 at t = 310 queues a 200ms pass (t = 510); cat4 at t = 390 must not postpone it.
            advance(80)
            arrive(gates, "cat3")
            advance(80)
            arrive(gates, "cat4")
            advance(119)
            assertEquals(listOf("cat1", "cat2"), viewModel.visibleCatalogIds())
            advance(1)
            assertEquals(listOf("cat1", "cat2", "cat3", "cat4"), viewModel.visibleCatalogIds())

            arrive(gates, "cat5")
            advance(80)
            assertEquals((1..5).map { "cat$it" }, viewModel.visibleCatalogIds())
        }

    @Test
    fun `Grid first render never postpones an earlier queued placeholder pass`() = runHomeTest {
        val gates = catalogGates("cat1", "cat2", "cat3")
        val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
        // Three pending loads queue the placeholder pass for t = 200.
        viewModel.startCatalogLoad(HomeLayout.GRID, gates.keys)

        // cat1 at t = 190: a fresh 150ms first render would land at t = 340, so the t = 200 pass is kept.
        advance(190)
        arrive(gates, "cat1")
        advance(9)
        assertEquals(emptyList<String>(), viewModel.visibleCatalogIds())
        advance(1)
        assertEquals(listOf("cat1"), viewModel.visibleCatalogIds())
    }

    @Test
    fun `an empty first catalog result does not count as first content in Modern or Grid`() = runHomeTest {
        for (layout in listOf(HomeLayout.MODERN, HomeLayout.GRID)) {
            val gates = catalogGates("cat1", "cat2", "cat3")
            val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
            viewModel.startCatalogLoad(layout, gates.keys)

            arrive(gates, "cat1", items = emptyList())
            advance(400)
            arrive(gates, "cat2")

            // Modern releases its hold 250ms after the first non-empty row, Grid renders it after 150ms.
            val firstContentMs = if (layout == HomeLayout.MODERN) 250L else 150L
            advance(firstContentMs - 1)
            assertEquals("$layout", emptyList<String>(), viewModel.visibleCatalogIds())
            advance(1)
            assertEquals("$layout", listOf("cat2"), viewModel.visibleCatalogIds())
            cancelViewModels()
        }
    }

    @Test
    fun `a row arriving during an in-flight update does not cancel it and gets an immediate follow-up`() =
        runHomeTest {
            val queuedCompute = ArrayDeque<Runnable>()
            val viewModel = newViewModel()
            viewModel.catalogUpdateComputeDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    queuedCompute.addLast(block)
                }
            }
            val published = CopyOnWriteArrayList<List<String>>()
            backgroundScope.launch {
                viewModel._uiState.map { it.visibleCatalogIds() }.distinctUntilChanged().collect { published += it }
            }
            viewModel._uiState.value = HomeUiState(
                homeLayout = HomeLayout.MODERN,
                layoutPreferencesReady = true,
                isLoading = true
            )
            viewModel.putCatalogRow(testRow("addon1", "cat1"))
            synchronized(viewModel.catalogStateLock) { viewModel.catalogOrder.add(key("cat2")) }
            viewModel.pendingCatalogLoads = 1

            // The first render starts and parks inside its off-main compute step.
            viewModel.scheduleUpdateCatalogRows(immediate = true)
            val firstPass = viewModel.catalogUpdateJob!!
            val zeroDelayRenderMarkedPending = viewModel.firstCatalogRenderPending
            assertTrue(queuedCompute.isNotEmpty())

            // The last catalog arrives while that pass is still computing.
            viewModel.replaceCatalogRow(key("cat2"), testRow("addon1", "cat2"))
            viewModel.pendingCatalogLoads = 0
            viewModel.scheduleUpdateCatalogRows()
            val firstPassCancelled = firstPass.isCancelled

            // Run every parked compute step before asserting, so a failure cannot leave a job that never ends.
            while (true) {
                runCurrent()
                queuedCompute.removeFirstOrNull()?.run() ?: break
            }
            assertFalse("A 0ms first render must not stay marked as pending", zeroDelayRenderMarkedPending)
            assertFalse("The in-flight first render must not be cancelled", firstPassCancelled)
            // Both passes published, and the follow-up ran without a debounce delay.
            assertEquals(0L, currentTime)
            assertEquals(listOf(listOf("cat1"), listOf("cat1", "cat2")), published.filter { it.isNotEmpty() })
        }

    @Test
    fun `an unchanged refresh that ends the startup hold still publishes the held rows`() = runHomeTest {
        val row = testRow("addon1", "cat1")
        val viewModel = newViewModel(
            catalogRepository = fakeCatalogRepository { flowOf(NetworkResult.Loading, NetworkResult.Success(row)) }
        )
        viewModel._uiState.value = HomeUiState(
            homeLayout = HomeLayout.MODERN,
            layoutPreferencesReady = true,
            isLoading = true
        )
        viewModel.putCatalogRow(row)
        viewModel.startupFlushHold = true
        viewModel.pendingCatalogLoads = 1

        val addon = testAddon("addon1", listOf("cat1"))
        viewModel.loadCatalogPipeline(addon, addon.catalogs.single(), viewModel.catalogLoadGeneration, isRefresh = true)
        runCurrent()

        assertEquals(listOf("cat1"), viewModel.visibleCatalogIds())
        assertFalse(viewModel._uiState.value.isLoading)
    }

    @Test
    fun `a restructured refresh held back for the focused row is applied once focus leaves it`() = runHomeTest {
        val oldRow = testRow("addon1", "cat1", listOf(testItem("a"), testItem("b"), testItem("c")))
        val freshRow = testRow("addon1", "cat1", listOf(testItem("b"), testItem("c"), testItem("d")))
        var response = oldRow
        val viewModel = homeWithSingleRow(
            row = oldRow,
            layout = HomeLayout.MODERN,
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(response))
            }
        )
        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))

        // The row still holds focus when the return-to-Home refresh lands.
        viewModel.setLiveFocusedRowKey(oldRow.stableKey())
        response = freshRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)

        assertEquals(
            "focused row is not rebuilt under the focus ring",
            listOf("a", "b", "c"),
            viewModel.rowItemIds("cat1")
        )
        assertEquals(listOf("a", "b", "c"), viewModel.visibleRowItemIds("cat1"))

        // Moving focus to another row applies the held page.
        viewModel.setLiveFocusedRowKey("other_row")
        advance(200)

        assertEquals(listOf("b", "c", "d"), viewModel.rowItemIds("cat1"))
        assertEquals(listOf("b", "c", "d"), viewModel.visibleRowItemIds("cat1"))
        assertTrue(viewModel.heldCatalogRowRefreshes.isEmpty())
    }

    @Test
    fun `a prepend held back for the focused row in Classic is applied once focus leaves it`() = runHomeTest {
        val oldRow = testRow("addon1", "cat1", listOf(testItem("b"), testItem("c")))
        val freshRow = testRow("addon1", "cat1", listOf(testItem("a"), testItem("b"), testItem("c")))
        var response = oldRow
        val viewModel = homeWithSingleRow(
            row = oldRow,
            layout = HomeLayout.CLASSIC,
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(response))
            }
        )

        viewModel.setLiveFocusedRowKey(oldRow.stableKey())
        response = freshRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)
        assertEquals(listOf("b", "c"), viewModel.rowItemIds("cat1"))

        viewModel.setLiveFocusedRowKey("other_row")
        advance(200)

        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))
        assertEquals(listOf("a", "b", "c"), viewModel.visibleRowItemIds("cat1"))
    }

    @Test
    fun `a later refresh that matches the row again drops the held page`() = runHomeTest {
        val oldRow = testRow("addon1", "cat1", listOf(testItem("a"), testItem("b"), testItem("c")))
        val restructuredRow = testRow("addon1", "cat1", listOf(testItem("b"), testItem("c")))
        var response = oldRow
        val viewModel = homeWithSingleRow(
            row = oldRow,
            layout = HomeLayout.MODERN,
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(response))
            }
        )

        viewModel.setLiveFocusedRowKey(oldRow.stableKey())
        response = restructuredRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)
        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))

        // The addon is back to what the row already shows, so the older held page is obsolete.
        response = oldRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)
        assertTrue(viewModel.heldCatalogRowRefreshes.isEmpty())

        viewModel.setLiveFocusedRowKey("other_row")
        advance(200)
        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))
        assertEquals(listOf("a", "b", "c"), viewModel.visibleRowItemIds("cat1"))
    }

    @Test
    fun `a user-requested refresh replaces the focused row and drops the held page`() = runHomeTest {
        val oldRow = testRow("addon1", "cat1", listOf(testItem("a"), testItem("b"), testItem("c")))
        val restructuredRow = testRow("addon1", "cat1", listOf(testItem("b"), testItem("c")))
        val userRefreshedRow = testRow("addon1", "cat1", listOf(testItem("x"), testItem("y")))
        var response = oldRow
        val viewModel = homeWithSingleRow(
            row = oldRow,
            layout = HomeLayout.MODERN,
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(response))
            }
        )

        viewModel.setLiveFocusedRowKey(oldRow.stableKey())
        response = restructuredRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)
        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))

        response = userRefreshedRow
        viewModel.refreshVisibleCatalogsPipeline(requestedByUser = true)
        advance(200)
        assertEquals(listOf("x", "y"), viewModel.rowItemIds("cat1"))
        assertTrue(viewModel.heldCatalogRowRefreshes.isEmpty())

        viewModel.setLiveFocusedRowKey("other_row")
        advance(200)
        assertEquals(listOf("x", "y"), viewModel.rowItemIds("cat1"))
        assertEquals(listOf("x", "y"), viewModel.visibleRowItemIds("cat1"))
    }

    @Test
    fun `a full catalog reload drops refresh results held for the previous rows`() = runHomeTest {
        val oldRow = testRow("addon1", "cat1", listOf(testItem("a"), testItem("b"), testItem("c")))
        val restructuredRow = testRow("addon1", "cat1", listOf(testItem("b"), testItem("c")))
        val reloadedRow = testRow("addon1", "cat1", listOf(testItem("x"), testItem("y")))
        var response = oldRow
        val viewModel = homeWithSingleRow(
            row = oldRow,
            layout = HomeLayout.MODERN,
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(response))
            }
        )

        viewModel.setLiveFocusedRowKey(oldRow.stableKey())
        response = restructuredRow
        viewModel.refreshVisibleCatalogsPipeline()
        advance(200)
        assertEquals(listOf("a", "b", "c"), viewModel.rowItemIds("cat1"))

        response = reloadedRow
        viewModel.loadAllCatalogsPipeline(
            listOf(testAddon("addon1", listOf("cat1"))),
            installedAddonsLoaded = true
        )
        advance(200)
        assertEquals(listOf("x", "y"), viewModel.rowItemIds("cat1"))
        assertTrue(viewModel.heldCatalogRowRefreshes.isEmpty())

        viewModel.setLiveFocusedRowKey("other_row")
        advance(200)
        assertEquals(listOf("x", "y"), viewModel.rowItemIds("cat1"))
        assertEquals(listOf("x", "y"), viewModel.visibleRowItemIds("cat1"))
    }

    @Test
    fun `catalog loads waiting for layout preferences keep the loader and leave no stale pending state`() =
        runHomeTest {
            val gates = catalogGates("cat3")
            val viewModel = newViewModel(catalogRepository = gatedCatalogRepository(gates))
            viewModel._uiState.value = HomeUiState(
                homeLayout = HomeLayout.MODERN,
                layoutPreferencesReady = false,
                isLoading = true
            )

            // A load cancelled while it waits must not leave catalogsLoadInProgress set.
            val cancelled = launch { viewModel.loadAll(testAddon("addon0", listOf("cat0"))) }
            runCurrent()
            assertTrue(viewModel.catalogsLoadInProgress)
            cancelled.cancelAndJoin()
            assertFalse(viewModel.catalogsLoadInProgress)

            // Two overlapping loads wait; only the newer one may launch its catalogs.
            val olderLoad = launch { viewModel.loadAll(testAddon("addon1", listOf("cat1", "cat2"))) }
            runCurrent()
            val newerLoad = launch { viewModel.loadAll(testAddon("addon2", listOf("cat3"))) }
            runCurrent()

            // An update pass before any eager load has launched must not end the startup loader.
            viewModel.updateCatalogRowsPipeline()
            assertTrue(viewModel._uiState.value.isLoading)

            viewModel._uiState.update { it.copy(layoutPreferencesReady = true) }
            olderLoad.join()
            newerLoad.join()
            assertEquals(1, viewModel.pendingCatalogLoads)

            gates.getValue("cat3").complete(NetworkResult.Success(testRow("addon2", "cat3")))
            runCurrent()
            assertEquals(0, viewModel.pendingCatalogLoads)
            assertFalse(viewModel.catalogsLoadInProgress)
            assertEquals(listOf("cat3"), viewModel.visibleCatalogIds())
        }

    @Test
    fun `media-server rows load before the installed addon manifests are ready`() = runHomeTest {
        val serverAddon = testAddon("server.plex1", listOf("lib1")).copy(name = "Plex", baseUrl = "nuvio-server://plex1")
        val viewModel = newViewModel(
            addonRepository = mockk(relaxed = true) {
                every { getInstalledAddons() } returns MutableStateFlow(emptyList())
                every { installedAddonsLoaded } returns MutableStateFlow(false)
            },
            serverCatalog = mockk(relaxed = true) {
                every { addons } returns MutableStateFlow(listOf(serverAddon))
            },
            catalogRepository = fakeCatalogRepository {
                flowOf(NetworkResult.Loading, NetworkResult.Success(testRow("server.plex1", "lib1")))
            }
        )
        viewModel._uiState.value = HomeUiState(
            homeLayout = HomeLayout.MODERN,
            layoutPreferencesReady = true,
            isLoading = true
        )

        viewModel.observeInstalledAddonsPipeline()
        runCurrent()

        assertEquals(listOf("lib1"), viewModel.visibleCatalogIds())
        assertNull(viewModel._uiState.value.error)
    }

    @Test
    fun `Continue Watching reads progress only after the watched-series cache has loaded`() = runHomeTest {
        val cacheLoaded = CompletableDeferred<Unit>()
        val progressSubscriptions = AtomicInteger(0)
        val viewModel = newViewModel(
            watchProgressRepository = defaultWatchProgressRepository().apply {
                every { allProgress } returns MutableStateFlow(emptyList<WatchProgress>())
                    .onStart { progressSubscriptions.incrementAndGet() }
            },
            watchedSeriesStateHolder = mockk(relaxed = true) {
                coEvery { loadFromDisk(any()) } coAnswers { cacheLoaded.await() }
            }
        )

        viewModel.loadContinueWatchingPipeline()
        runCurrent()
        assertEquals(0, progressSubscriptions.get())

        cacheLoaded.complete(Unit)
        runCurrent()
        assertTrue(progressSubscriptions.get() > 0)
    }

    // endregion

    // region Profile switch

    @Test
    fun `profile switch ends the startup hold, drops its flush jobs and clears prefetched catalogs`() = runHomeTest {
        val activeProfileId = MutableStateFlow(1)
        val gates = catalogGates("cat1", "cat2")
        val catalogRepository = gatedCatalogRepository(gates)
        val viewModel = profileSwitchingViewModel(activeProfileId, catalogRepository = catalogRepository)
        runCurrent()
        viewModel.startCatalogLoad(HomeLayout.MODERN, gates.keys)
        // cat1 arms the first-success window next to the deadline; cat2 never answers.
        arrive(gates, "cat1")

        activeProfileId.value = 2
        runCurrent()

        assertFalse(viewModel.startupFlushHold)
        assertNull(viewModel.startupFirstSuccessFlushJob)
        assertNull(viewModel.startupFlushDeadlineJob)
        verify(exactly = 1) { catalogRepository.clearPrefetchedCatalogs() }
        // Without the hold, the loaded row is published for the new profile.
        advance(150)
        assertEquals(listOf("cat1"), viewModel.visibleCatalogIds())
    }

    @Test
    fun `profile switch republishes loaded rows when the addons do not change`() = runHomeTest {
        val activeProfileId = MutableStateFlow(1)
        val viewModel = profileSwitchingViewModel(activeProfileId)
        runCurrent()
        viewModel.putCatalogRow(testRow("addon1", "cat1"))
        viewModel._uiState.update {
            it.copy(homeLayout = HomeLayout.MODERN, layoutPreferencesReady = true, catalogRows = emptyList())
        }

        activeProfileId.value = 2
        advance(150)

        assertEquals(listOf("cat1"), viewModel.visibleCatalogIds())
    }

    @Test
    fun `profile switch reschedules a queued terminal update so the loader still ends`() = runHomeTest {
        val activeProfileId = MutableStateFlow(1)
        val viewModel = profileSwitchingViewModel(activeProfileId)
        runCurrent()
        viewModel._uiState.value = HomeUiState(
            homeLayout = HomeLayout.MODERN,
            layoutPreferencesReady = true,
            isLoading = true
        )
        // Every eager load failed: no rows, nothing pending, and the terminal update is queued.
        viewModel.pendingCatalogLoads = 0
        viewModel.catalogsLoadInProgress = false
        viewModel.scheduleUpdateCatalogRows()

        activeProfileId.value = 2
        advance(80)

        assertFalse(viewModel._uiState.value.isLoading)
    }

    @Test
    fun `profile switch during the startup hold re-arms the safety deadline`() = runHomeTest {
        val activeProfileId = MutableStateFlow(1)
        val viewModel = profileSwitchingViewModel(activeProfileId, catalogRepository = gatedCatalogRepository(emptyMap()))
        runCurrent()
        viewModel.startCatalogLoad(HomeLayout.MODERN, listOf("cat1", "cat2"))
        assertTrue(viewModel.startupFlushHold)

        activeProfileId.value = 2
        advance(HomeViewModel.STARTUP_FLUSH_DEADLINE_MS - 1)
        assertTrue(viewModel._uiState.value.isLoading)
        advance(1)

        // The deadline releases the hold and shows the placeholders.
        assertFalse(viewModel._uiState.value.isLoading)
        assertTrue(viewModel._uiState.value.homeRows.isNotEmpty())
    }

    @Test
    fun `profile switch restarts watched badge observers when the catalogs do not reload`() = runHomeTest {
        val activeProfileId = MutableStateFlow(1)
        // Each subscription reads the watched movies of the profile that is active at that moment.
        val watchProgressRepository = defaultWatchProgressRepository().apply {
            every { observeWatchedMovieIds() } answers {
                flowOf(if (activeProfileId.value == 1) setOf("tt1") else setOf("tt2"))
            }
        }
        val viewModel = profileSwitchingViewModel(activeProfileId, watchProgressRepository = watchProgressRepository)
        runCurrent()
        val row = testRow("addon1", "cat1", items = listOf(testItem("tt1"), testItem("tt2")))
        viewModel._uiState.update { it.copy(catalogRows = listOf(row)) }
        viewModel.reconcilePosterStatusObserversPipeline(listOf(row))
        runCurrent()
        assertEquals(mapOf("tt1" to true, "tt2" to false), viewModel.movieWatchedBadges("tt1", "tt2"))
        val badgeStates = CopyOnWriteArrayList<Map<String, Boolean>>()
        backgroundScope.launch { viewModel._uiState.collect { badgeStates += it.movieWatchedStatus } }

        activeProfileId.value = 2
        runCurrent()

        assertTrue("Profile 1 badges must be cleared before profile 2 loads", badgeStates.any { it.isEmpty() })
        assertEquals(mapOf("tt1" to false, "tt2" to true), viewModel.movieWatchedBadges("tt1", "tt2"))
    }

    // endregion

    // region Lazy re-queue of discarded loads

    @Test
    fun `a discarded load of an enabled Home row is re-queued as lazy and loads when shown`() = runHomeTest {
        val lazyAddon = testAddon("addon1", listOf("cat1"))
        for (startedByHero in listOf(false, true)) {
            // The first request ends after Loading only, as a discarded load does; later ones succeed.
            val calls = AtomicInteger(0)
            val viewModel = newViewModel(
                catalogRepository = fakeCatalogRepository {
                    if (calls.incrementAndGet() == 1) {
                        flowOf(NetworkResult.Loading)
                    } else {
                        flowOf(NetworkResult.Loading, NetworkResult.Success(testRow("addon1", "cat1")))
                    }
                }
            )
            viewModel._uiState.value = HomeUiState(
                homeLayout = HomeLayout.MODERN,
                layoutPreferencesReady = true,
                isLoading = true
            )
            if (startedByHero) {
                // The hero needs a Home row that is still a lazy placeholder.
                viewModel.addonsCache = listOf(lazyAddon)
                viewModel.currentHeroCatalogKeys = listOf(key("cat1"))
                synchronized(viewModel.catalogStateLock) { viewModel.catalogOrder.add(key("cat1")) }
                viewModel.addPlaceholder("cat1")
                viewModel.loadHeroCatalogsPipeline()
            } else {
                viewModel.loadAll(lazyAddon)
            }
            advance(80)
            assertTrue("startedByHero=$startedByHero", viewModel.isQueuedAsLazy("cat1"))
            assertTrue("startedByHero=$startedByHero", viewModel.hasPlaceholder("cat1"))
            assertFalse("The last discarded load must end the loader", viewModel._uiState.value.isLoading)

            viewModel.requestLazyCatalogLoad(key("cat1"))
            advance(80)
            assertEquals("startedByHero=$startedByHero", listOf("cat1"), viewModel.visibleCatalogIds())
            cancelViewModels()
        }
    }

    @Test
    fun `a discarded load is dropped in Grid, for hero-only rows, after a profile switch, or once loaded`() =
        runHomeTest {
            data class Case(
                val name: String,
                val layout: HomeLayout = HomeLayout.MODERN,
                val isHeroOnly: Boolean = false,
                val switchProfileDuringLoad: Boolean = false,
                val alreadyLoaded: Boolean = false
            )
            val cases = listOf(
                Case("Grid", layout = HomeLayout.GRID),
                Case("hero-only", isHeroOnly = true),
                Case("profile switch", switchProfileDuringLoad = true),
                Case("already loaded", alreadyLoaded = true)
            )
            val addon = testAddon("addon1", listOf("cat1"))
            for (case in cases) {
                val activeProfileId = MutableStateFlow(1)
                val viewModel = newViewModel(
                    profileManager = mockk(relaxed = true) {
                        every { activeProfileReady } returns MutableStateFlow(false)
                        every { this@mockk.activeProfileId } returns activeProfileId
                    },
                    catalogRepository = fakeCatalogRepository {
                        flow {
                            emit(NetworkResult.Loading)
                            if (case.switchProfileDuringLoad) activeProfileId.value = 2
                        }
                    }
                )
                viewModel._uiState.value = HomeUiState(
                    homeLayout = case.layout,
                    layoutPreferencesReady = true,
                    isLoading = true
                )
                if (case.alreadyLoaded) viewModel.replaceCatalogRow(key("cat1"), testRow("addon1", "cat1"))
                viewModel.addPlaceholder("cat1")
                viewModel.pendingCatalogLoads = 1

                viewModel.loadCatalogPipeline(
                    addon,
                    addon.catalogs.single(),
                    viewModel.catalogLoadGeneration,
                    isHeroOnly = case.isHeroOnly
                )
                runCurrent()

                assertEquals(case.name, 0, viewModel.pendingCatalogLoads)
                assertFalse(case.name, viewModel.isQueuedAsLazy("cat1"))
                assertFalse(case.name, viewModel.hasPlaceholder("cat1"))
                cancelViewModels()
            }
        }

    @Test
    fun `overlapping loads of one row keep its placeholder and only the last discarded load re-queues it`() =
        runHomeTest {
            val firstGate = CompletableDeferred<Unit>()
            val secondGate = CompletableDeferred<Unit>()
            val calls = AtomicInteger(0)
            val viewModel = newViewModel(
                catalogRepository = fakeCatalogRepository {
                    val gate = if (calls.incrementAndGet() == 1) firstGate else secondGate
                    flow {
                        emit(NetworkResult.Loading)
                        gate.await()
                    }
                }
            )
            viewModel._uiState.value = HomeUiState(
                homeLayout = HomeLayout.MODERN,
                layoutPreferencesReady = true,
                isLoading = true
            )
            val addon = testAddon("addon1", listOf("cat1"))
            viewModel.addPlaceholder("cat1")
            viewModel.pendingCatalogLoads = 2
            repeat(2) {
                viewModel.loadCatalogPipeline(addon, addon.catalogs.single(), viewModel.catalogLoadGeneration)
            }
            runCurrent()

            // The first load ends while the second is still in flight.
            firstGate.complete(Unit)
            runCurrent()
            assertFalse(viewModel.isQueuedAsLazy("cat1"))
            assertTrue(viewModel.hasPlaceholder("cat1"))

            secondGate.complete(Unit)
            runCurrent()
            assertTrue(viewModel.isQueuedAsLazy("cat1"))
            assertTrue(viewModel.hasPlaceholder("cat1"))
        }

    // endregion

    // region MDBList, hero and episode shuffle

    @Test
    fun `MDBList batch requests every item at once and keeps completed ratings when cancelled`() = runBlocking {
        val items = (1..6).map { testItem("tt$it") }
        val requested = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
        val allRequested = CompletableDeferred<Unit>()
        val answerEveryItem = AtomicBoolean(false)
        val mdbListRepository = mockk<MDBListRepository>(relaxed = true) {
            every { isAvailable(any()) } returns true
            coEvery { getRatingsForMeta(any(), any(), any()) } coAnswers {
                val id = arg<String>(1)
                if (requested.add(id) && requested.size == items.size) allRequested.complete(Unit)
                if (id != "tt1" && !answerEveryItem.get()) awaitCancellation()
                MDBListRatingsResult(MDBListRatings(imdb = 7.9), hasImdbRating = true)
            }
        }
        val row = testRow("addon1", "cat1", items = items)
        val viewModel = newViewModel(mdbListRepository = mdbListRepository)
        viewModel.currentMdbListSettings = MDBListSettings(enabled = true, apiKey = "k", showOnHero = true)
        viewModel.replaceCatalogRow(key("cat1"), row)
        viewModel._uiState.value = viewModel._uiState.value.copy(catalogRows = listOf(row))

        // Requests start together (no per-item cap), so the ratings loader can send them as one batch.
        val batch = launch(Dispatchers.IO) { viewModel.batchFetchRatingsForItems(items) }
        val allRequestedInTime = withTimeoutOrNull(30_000) { allRequested.await() } != null
        assertTrue("Every item must be requested concurrently, got $requested", allRequestedInTime)
        // Another batch has since claimed tt1; this batch must only release the items it still owns.
        val otherBatch = Any()
        viewModel.mdbBatchInFlightOwners["tt1"] = otherBatch
        batch.cancelAndJoin()
        assertEquals(mapOf("tt1" to 7.9, "tt2" to null), viewModel.mdbImdbRatings("tt1", "tt2"))
        assertTrue(viewModel.mdbBatchInFlightOwners["tt1"] === otherBatch)

        // The cancelled batch released its unfinished items, so the next batch requests and applies all of them.
        answerEveryItem.set(true)
        viewModel.batchFetchRatingsForItems(items.drop(1))
        val ids = items.map { it.id }.toTypedArray()
        assertEquals(ids.associateWith { 7.9 }, viewModel.mdbImdbRatings(*ids))
    }

    @Test
    fun `MDBList row-focus prefetch covers the focused and next row in Classic and Grid`() = runBlocking {
        val requestedIds = Collections.synchronizedList(mutableListOf<String>())
        val mdbListRepository = mockk<MDBListRepository>(relaxed = true) {
            every { isAvailable(any()) } returns true
            coEvery { getRatingsForMeta(any(), any(), any()) } coAnswers {
                requestedIds += arg<String>(1)
                MDBListRatingsResult(MDBListRatings(imdb = 8.0), hasImdbRating = true)
            }
        }
        val rows = (1..3).map { i -> testRow("addon1", "cat$i", items = listOf(testItem("tt${i}00"))) }
        for (layout in listOf(HomeLayout.CLASSIC, HomeLayout.GRID)) {
            requestedIds.clear()
            val viewModel = newViewModel(mdbListRepository = mdbListRepository)
            viewModel.currentMdbListSettings = MDBListSettings(enabled = true, apiKey = "k", showOnHero = true)
            rows.forEach { viewModel.replaceCatalogRow(key(it.catalogId), it) }
            viewModel._uiState.value = viewModel._uiState.value.copy(homeLayout = layout, catalogRows = rows)

            viewModel.batchFetchRatingsForRowAndNext(rows.first().stableKey())

            assertEquals("$layout", setOf("tt100", "tt200"), requestedIds.toSet())
        }
    }

    @Test
    fun `cached hero enrichment publishes atomically without flickering base hero items`() = runHomeTest {
        val baseItem = testItem("tt500").copy(name = "Base Title")
        val enrichedItem = baseItem.copy(name = "Enriched Title", logo = "https://example.com/logo.png")
        val enricher = mockk<MetaPreviewEnricher>(relaxed = true) {
            coEvery { enrich(any(), any(), any()) } returns listOf(enrichedItem)
        }
        val viewModel = newViewModel(metaPreviewEnricher = enricher)
        viewModel.currentTmdbSettings = TmdbSettings(
            enabled = true,
            modernHomeEnabled = true,
            useArtwork = true,
            useBasicInfo = true
        )
        viewModel.currentHeroCatalogKeys = listOf(key("cat1"))
        viewModel._uiState.update {
            it.copy(homeLayout = HomeLayout.MODERN, heroSectionEnabled = true, layoutPreferencesReady = true)
        }
        viewModel.putCatalogRow(testRow("addon1", "cat1", items = listOf(baseItem)))

        // The first pass enriches the hero and caches the result.
        viewModel.updateCatalogRowsPipeline()
        viewModel.heroEnrichmentJob?.join()
        assertEquals(listOf(enrichedItem), viewModel._uiState.value.heroItems)

        val heroNames = CopyOnWriteArrayList<List<String>>()
        backgroundScope.launch { viewModel._uiState.collect { state -> heroNames += state.heroItems.map { it.name } } }

        // A new row changes the catalog rows while the hero stays the same.
        viewModel.putCatalogRow(testRow("addon1", "cat2", items = listOf(testItem("tt501"))))
        viewModel.updateCatalogRowsPipeline()
        viewModel.heroEnrichmentJob?.join()

        assertFalse("Base hero item was published: $heroNames", heroNames.any { "Base Title" in it })
        assertEquals(listOf(enrichedItem), viewModel._uiState.value.heroItems)
    }

    @Test
    fun `enabling episode shuffle waits for the real watched map instead of pairing a stale empty one`() =
        runHomeTest {
            val shuffleProfiles = MutableStateFlow(EpisodeShuffleProfile(profileId = 1, available = false))
            val watchedGate = CompletableDeferred<List<WatchedItem>>()
            val viewModel = newViewModel(
                episodeShuffleStore = mockk(relaxed = true) { every { profiles } returns shuffleProfiles },
                watchProgressRepository = defaultWatchProgressRepository().apply {
                    every { watchedItems } returns flow { emit(watchedGate.await()) }
                }
            )
            // Show 1 has two aired episodes; S1E1 is watched, so shuffle may only pick S1E2.
            viewModel.cwMetaCache["series:show1"] = CwMetaSummary(
                id = "show1",
                name = "Show 1",
                poster = null,
                backdropUrl = null,
                logo = null,
                description = null,
                genres = emptyList(),
                releaseInfo = null,
                imdbRating = null,
                language = null,
                country = null,
                videos = listOf(
                    CwVideoSummary("show1:1:1", "Ep 1", "2020-01-01", null, 1, 1, "Desc 1", true),
                    CwVideoSummary("show1:1:2", "Ep 2", "2020-01-02", null, 1, 2, "Desc 2", true)
                )
            )
            val nextUp = ContinueWatchingItem.NextUp(
                NextUpInfo(
                    contentId = "show1",
                    contentType = "series",
                    name = "Show 1",
                    poster = null,
                    backdrop = null,
                    logo = null,
                    videoId = "show1:1:2",
                    season = 1,
                    episode = 2,
                    episodeTitle = "Ep 2",
                    thumbnail = null,
                    lastWatched = 100L,
                    sortTimestamp = 100L
                )
            )
            viewModel._uiState.value = HomeUiState(
                isLoading = false,
                layoutPreferencesReady = true,
                continueWatchingItems = listOf(nextUp)
            )
            val shuffledEpisodes = CopyOnWriteArrayList<Int>()
            backgroundScope.launch {
                viewModel.uiState.collect { state ->
                    state.continueWatchingItems
                        .filterIsInstance<ContinueWatchingItem.NextUp>()
                        .filter { it.shufflePlayback }
                        .forEach { shuffledEpisodes += it.info.episode }
                }
            }
            runCurrent()

            // Enable shuffle without watched episodes while watchedItems has not emitted yet.
            shuffleProfiles.value = EpisodeShuffleProfile(
                profileId = 1,
                available = true,
                shows = mapOf("show1" to EpisodeShuffleSettings(enabled = true, includeWatched = false))
            )
            advance(1_000)
            assertEquals(emptyList<Int>(), shuffledEpisodes)

            watchedGate.complete(listOf(WatchedItem("show1", "series", "Show 1", 1, 1, 100L)))
            runCurrent()

            assertTrue(shuffledEpisodes.isNotEmpty())
            assertEquals(setOf(2), shuffledEpisodes.toSet())
        }

    // endregion

    // region Fixtures

    private fun runHomeTest(block: suspend TestScope.() -> Unit) = runTest(mainDispatcherRule.dispatcher) {
        try {
            block()
        } finally {
            cancelViewModels()
        }
    }

    private suspend fun cancelViewModels() {
        created.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        created.clear()
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun catalogGates(vararg catalogIds: String): CatalogGates =
        catalogIds.associateWith { CompletableDeferred<NetworkResult<CatalogRow>>() }

    private fun TestScope.arrive(
        gates: CatalogGates,
        catalogId: String,
        items: List<MetaPreview> = listOf(testItem("${catalogId}_item1"))
    ) {
        gates.getValue(catalogId).complete(NetworkResult.Success(testRow("addon1", catalogId, items)))
        runCurrent()
    }

    private fun fakeCatalogRepository(answer: (catalogId: String) -> Flow<NetworkResult<CatalogRow>>): CatalogRepository =
        mockk(relaxed = true) {
            every {
                getCatalog(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            } answers { answer(arg(3)) }
        }

    /** Each catalog answers when its gate completes; catalogs without a gate never answer. */
    private fun gatedCatalogRepository(gates: CatalogGates): CatalogRepository = fakeCatalogRepository { catalogId ->
        flow {
            emit(NetworkResult.Loading)
            emit(gates[catalogId]?.await() ?: awaitCancellation())
        }
    }

    private suspend fun HomeViewModel.loadAll(addon: Addon) =
        loadAllCatalogsPipeline(listOf(addon), installedAddonsLoaded = true)

    private suspend fun HomeViewModel.startCatalogLoad(layout: HomeLayout, catalogIds: Collection<String>) {
        _uiState.value = HomeUiState(homeLayout = layout, layoutPreferencesReady = true, isLoading = true)
        loadAll(testAddon("addon1", catalogIds.toList()))
    }

    private fun key(catalogId: String) = "addon1_movie_$catalogId"

    private fun HomeViewModel.putCatalogRow(row: CatalogRow) {
        val rowKey = "${row.addonId}_movie_${row.catalogId}"
        synchronized(catalogStateLock) { catalogOrder.add(rowKey) }
        replaceCatalogRow(rowKey, row)
    }

    private fun TestScope.homeWithSingleRow(
        row: CatalogRow,
        layout: HomeLayout,
        catalogRepository: CatalogRepository
    ): HomeViewModel {
        val viewModel = newViewModel(catalogRepository = catalogRepository)
        viewModel.addonsCache = listOf(testAddon("addon1", listOf(row.catalogId)))
        viewModel._uiState.value = HomeUiState(
            homeLayout = layout,
            layoutPreferencesReady = true,
            isLoading = false
        )
        viewModel.putCatalogRow(row)
        viewModel.scheduleUpdateCatalogRows(immediate = true)
        advance(0)
        return viewModel
    }

    private fun HomeViewModel.rowItemIds(catalogId: String): List<String> =
        readCatalogRow(key(catalogId))?.items?.map { it.id }.orEmpty()

    private fun HomeViewModel.visibleRowItemIds(catalogId: String): List<String> =
        _uiState.value.catalogRows.first { it.catalogId == catalogId }.items.map { it.id }

    private fun HomeViewModel.addPlaceholder(catalogId: String) = synchronized(catalogStateLock) {
        placeholderDescriptors.add(
            HomeViewModel.PlaceholderDescriptor(
                key(catalogId), "addon1", "Addon addon1", "https://addon1.example",
                catalogId, "Catalog $catalogId", "movie", "Catalog $catalogId"
            )
        )
    }

    private fun HomeViewModel.isQueuedAsLazy(catalogId: String) =
        synchronized(catalogStateLock) { key(catalogId) in pendingLazyCatalogs }

    private fun HomeViewModel.hasPlaceholder(catalogId: String) =
        synchronized(catalogStateLock) { placeholderDescriptors.any { it.catalogKey == key(catalogId) } }

    /** Catalog rows on screen with content; placeholders and empty results are left out. */
    private fun HomeUiState.visibleCatalogIds() = catalogRows.filter { it.items.isNotEmpty() }.map { it.catalogId }

    private fun HomeViewModel.visibleCatalogIds() = _uiState.value.visibleCatalogIds()


    private fun HomeViewModel.movieWatchedBadges(vararg ids: String) =
        ids.associateWith { _uiState.value.movieWatchedStatus[homeItemStatusKey(it, "movie")] }

    private fun HomeViewModel.mdbImdbRatings(vararg ids: String): Map<String, Double?> {
        val items = _uiState.value.catalogRows.single().items.associateBy { it.id }
        return ids.associateWith { items.getValue(it).mdbListRatings?.imdb }
    }

    private fun testItem(id: String): MetaPreview = MetaPreview(
        id = id,
        type = ContentType.MOVIE,
        name = "Movie $id",
        poster = "https://example.com/$id.jpg",
        posterShape = PosterShape.POSTER,
        background = "https://example.com/$id-bg.jpg",
        logo = null,
        description = "Desc",
        releaseInfo = "2025",
        imdbRating = 7.5f,
        genres = listOf("Drama")
    )

    private fun testRow(
        addonId: String,
        catalogId: String,
        items: List<MetaPreview> = listOf(testItem("${catalogId}_item1"))
    ): CatalogRow = CatalogRow(
        addonId = addonId,
        addonName = "Addon $addonId",
        addonBaseUrl = "https://$addonId.example",
        catalogId = catalogId,
        catalogName = "Catalog $catalogId",
        type = ContentType.MOVIE,
        items = items
    )

    private fun testAddon(addonId: String, catalogIds: List<String>): Addon = Addon(
        id = addonId,
        name = "Addon $addonId",
        version = "1.0",
        description = null,
        logo = null,
        baseUrl = "https://$addonId.example",
        catalogs = catalogIds.map { id ->
            CatalogDescriptor(type = ContentType.MOVIE, id = id, name = "Catalog $id", rawType = "movie")
        },
        types = listOf(ContentType.MOVIE),
        resources = emptyList()
    )

    private fun defaultWatchProgressRepository(): WatchProgressRepository = mockk(relaxed = true) {
        every { progressProviderResolved } returns MutableStateFlow(true)
        every { observeRemoteProgressLoaded() } returns MutableStateFlow(true)
        every { watchedItems } returns MutableStateFlow(emptyList())
        every { allProgress } returns MutableStateFlow(emptyList())
        every { observeNextUpSeeds() } returns MutableStateFlow(emptyList())
        every { observeWatchedMovieIds() } returns MutableStateFlow(emptySet())
    }

    /** A view model whose profile is ready, so it reacts to [activeProfileId] switches. */
    private fun profileSwitchingViewModel(
        activeProfileId: MutableStateFlow<Int>,
        catalogRepository: CatalogRepository = mockk(relaxed = true),
        watchProgressRepository: WatchProgressRepository = defaultWatchProgressRepository()
    ): HomeViewModel {
        val profileManager = mockk<ProfileManager>(relaxed = true) {
            every { activeProfileReady } returns MutableStateFlow(true)
            every { this@mockk.activeProfileId } returns activeProfileId
        }
        return newViewModel(
            profileManager = profileManager,
            catalogRepository = catalogRepository,
            watchProgressRepository = watchProgressRepository
        )
    }

    /** In-memory stores, so no DataStore write can outlive the test and touch a deleted directory. */
    private fun inMemoryStoreFactory(): ProfileDataStoreFactory {
        val stores = ConcurrentHashMap<Pair<Int, String>, TestPreferencesStore>()
        return mockk<ProfileDataStoreFactory> {
            every { get(any(), any()) } answers {
                stores.computeIfAbsent(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() }
            }
            every { isProfileDeleted(any()) } returns false
        }
    }

    private fun newViewModel(
        profileManager: ProfileManager = mockk(relaxed = true) {
            every { activeProfileReady } returns MutableStateFlow(false)
            every { activeProfileId } returns MutableStateFlow(1)
        },
        addonRepository: AddonRepository = mockk(relaxed = true) {
            every { getInstalledAddons() } returns MutableStateFlow(emptyList())
            every { installedAddonsLoaded } returns MutableStateFlow(true)
        },
        serverCatalog: ServerCatalog = mockk(relaxed = true) {
            every { addons } returns MutableStateFlow(emptyList())
        },
        catalogRepository: CatalogRepository = mockk(relaxed = true),
        watchProgressRepository: WatchProgressRepository = defaultWatchProgressRepository(),
        mdbListRepository: MDBListRepository = mockk(relaxed = true),
        episodeShuffleStore: EpisodeShuffleStore = mockk(relaxed = true) {
            every { profiles } returns MutableStateFlow(EpisodeShuffleProfile(profileId = 1))
        },
        watchedSeriesStateHolder: WatchedSeriesStateHolder? = null,
        metaPreviewEnricher: MetaPreviewEnricher = mockk(relaxed = true)
    ): HomeViewModel {
        val resolvedWatchedSeriesHolder =
            watchedSeriesStateHolder ?: WatchedSeriesStateHolder(inMemoryStoreFactory(), profileManager)
        val layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { heroCatalogSelections } returns MutableStateFlow(emptyList())
            every { showUnairedNextUp } returns MutableStateFlow(true)
            every { showPremieresInCw } returns MutableStateFlow(false)
            every { continueWatchingSortMode } returns MutableStateFlow(com.nuvio.tv.domain.model.ContinueWatchingSortMode.DEFAULT)
            every { nextUpFromFurthestEpisode } returns MutableStateFlow(false)
            every { detailImdbRatingsVisibility } returns MutableStateFlow(com.nuvio.tv.domain.model.DetailImdbRatingsVisibility.SHOW_ALL)
        }
        val cwEnrichmentCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true) {
            every { cacheCleared } returns MutableStateFlow(0)
        }
        val traktSettingsDataStore = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { watchProgressSource } returns MutableStateFlow(com.nuvio.tv.data.local.WatchProgressSource.NUVIO_SYNC)
            every { continueWatchingDaysCap } returns MutableStateFlow(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            every { dismissedNextUpKeys } returns MutableStateFlow(emptySet())
        }
        val startupSyncService = mockk<com.nuvio.tv.core.sync.StartupSyncService>(relaxed = true) {
            every { manualAddonRefreshes } returns MutableSharedFlow()
        }
        val simklSyncRepository = mockk<com.nuvio.tv.data.simkl.SimklSyncRepository>(relaxed = true) {
            every { state } returns MutableStateFlow(com.nuvio.tv.data.simkl.SimklSyncState())
        }
        val authSessionNoticeDataStore = mockk<com.nuvio.tv.data.local.AuthSessionNoticeDataStore>(relaxed = true) {
            every { pendingNotice } returns MutableStateFlow(null)
        }
        val libraryRepository = mockk<com.nuvio.tv.domain.repository.LibraryRepository>(relaxed = true) {
            every { sourceMode } returns MutableStateFlow(com.nuvio.tv.domain.model.LibrarySourceMode.LOCAL)
            every { listTabs } returns MutableStateFlow(emptyList())
        }
        val calendarRepository = mockk<CalendarRepository>(relaxed = true) {
            every { premieres } returns flowOf(emptyList())
            every { premiereRefreshIds } returns flowOf(emptySet())
        }
        val viewModel = HomeViewModel(
            appContext = mockk<Context>(relaxed = true),
            addonRepository = addonRepository,
            startupSyncService = startupSyncService,
            catalogRepository = catalogRepository,
            watchProgressRepository = watchProgressRepository,
            libraryRepository = libraryRepository,
            metaRepository = mockk(relaxed = true),
            episodeShuffleStore = episodeShuffleStore,
            episodeShuffle = EpisodeShuffle(),
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPreferenceDataStore,
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = traktSettingsDataStore,
            authSessionNoticeDataStore = authSessionNoticeDataStore,
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            mdbListRepository = mdbListRepository,
            imdbEpisodeRatingsRepository = mockk(relaxed = true),
            trailerService = mockk(relaxed = true),
            watchedSeriesStateHolder = resolvedWatchedSeriesHolder,
            cwEnrichmentCache = cwEnrichmentCache,
            profileManager = profileManager,
            tvRecommendationManager = mockk(relaxed = true),
            simklSyncRepository = simklSyncRepository,
            simklRewatchWriter = mockk(relaxed = true),
            serverCatalog = serverCatalog,
            calendarRepository = calendarRepository,
            trailerPlayerPool = mockk(relaxed = true),
            backgroundTrailerController = mockk(relaxed = true),
            metaPreviewEnricher = metaPreviewEnricher
        )
        viewModel.startupGracePeriodActive = false
        viewModel.currentTmdbSettings = TmdbSettings(enabled = false)
        // Keep catalog updates, their clock and shuffle on virtual time.
        val testDispatcher = mainDispatcherRule.dispatcher
        viewModel.catalogUpdateComputeDispatcher = testDispatcher
        viewModel.catalogUpdateClockMs = { testDispatcher.scheduler.currentTime }
        viewModel.shuffleComputeDispatcher = testDispatcher
        created += viewModel
        return viewModel
    }

    // endregion
}
