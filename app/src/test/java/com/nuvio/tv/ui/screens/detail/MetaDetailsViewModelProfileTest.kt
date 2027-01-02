package com.nuvio.tv.ui.screens.detail

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.BackgroundTrailerController
import com.nuvio.tv.core.player.TrailerPlayerPool
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WATCHED_SERIES_IDS_KEY
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.local.watchedSeriesFactory
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklSyncRepository
import com.nuvio.tv.data.simkl.SimklSyncState
import com.nuvio.tv.data.wetrakr.WeTrakrAuthScope
import com.nuvio.tv.data.wetrakr.WeTrakrAuthState
import com.nuvio.tv.data.wetrakr.WeTrakrAuthStore
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.profileManagerMock
import com.nuvio.tv.testWatchProgress
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
class MetaDetailsViewModelProfileTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val contentId = "tt_show"
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(false)
    private val profileManager = profileManagerMock(activeProfileIds, ready)

    private val reads: MutableList<Pair<Int, String>> = Collections.synchronizedList(mutableListOf())
    private val remoteLoadWaits: MutableList<Pair<Int, Boolean>> = Collections.synchronizedList(mutableListOf())
    private val remoteLoadedByProfile = ConcurrentHashMap<Int, MutableStateFlow<Boolean>>()

    private val completedS1E1 = completed(1, 1)
    private val episodeProgress = mapOf(
        1 to MutableStateFlow<Map<Pair<Int, Int>, WatchProgress>>(emptyMap()),
        3 to MutableStateFlow(mapOf((1 to 1) to completedS1E1))
    )
    private val watchedEpisodes = mapOf(1 to emptySet(), 3 to setOf(1 to 1))
    private val allProgressByProfile = mapOf(1 to emptyList(), 3 to listOf(completed(null, null)))
    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = watchedSeriesFactory(stores)

    private val watchProgressRepository = mockk<WatchProgressRepository>(relaxed = true) {
        every { getAllEpisodeProgress(contentId, any<Int>()) } answers { episodeProgressOf(secondArg()) }
        every { getAllEpisodeProgress(contentId) } answers { episodeProgressOf(activeProfileIds.value) }
        every { allProgress } returns activeProfileIds.flatMapLatest { pid -> reads += pid to "allProgress"; flowOf(allProgressByProfile.getValue(pid)) }
        every { progressProviderResolved } returns MutableStateFlow(true)
        every { observeRemoteProgressLoaded() } returns MutableStateFlow(true)
        every { observeRemoteProgressLoaded(any<Int>()) } answers {
            val pid = firstArg<Int>()
            remoteLoadWaits += pid to ready.value
            remoteLoadedByProfile.computeIfAbsent(pid) { MutableStateFlow(true) }
        }
        every { activeProviderOwnsCompletedHistoryProjection() } returns true
        every { isWatchedByVideoId(any(), any()) } returns null
        every { getProgress(any()) } returns flowOf(null)
        every { continueWatching } returns flowOf(emptyList())
        every { observeWatchedMovieIds() } returns flowOf(emptySet())
    }

    private val watchedItemsPreferences = mockk<WatchedItemsPreferences>(relaxed = true) {
        every { getWatchedEpisodesForContent(contentId, any()) } answers {
            val pid = secondArg<Int>()
            reads += pid to "watched"
            flowOf(watchedEpisodes.getValue(pid))
        }
        every { getWatchedEpisodesWithTimestamps(any()) } returns flowOf(emptyMap())
    }

    private fun episodeProgressOf(profileId: Int): Flow<Map<Pair<Int, Int>, WatchProgress>> {
        reads += profileId to "progress"
        return episodeProgress.getValue(profileId)
    }

    @Test
    fun `a series opened before resolution shows and badges only the resolved profile's episodes`() =
        checkResolvedProfile("series")

    @Test
    fun `an other-type item opened before resolution shows only the resolved profile's progress`() =
        checkResolvedProfile("other")

    private fun checkResolvedProfile(itemType: String) = runTest(mainDispatcherRule.dispatcher) {
        val holder = WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher)
        val viewModel = viewModel(itemType, holder)
        advanceUntilIdle()
        assertEquals(emptyList<Any>(), reads.toList())

        activeProfileIds.value = 3
        ready.value = true
        advanceUntilIdle()

        if (itemType == "series") {
            assertEquals(setOf(1 to 1), viewModel.state().watchedEpisodes)
            assertEquals(mapOf((1 to 1) to completedS1E1), viewModel.state().episodeProgressMap)
            assertEquals(setOf(contentId), holder.fullyWatchedSeriesIds.value)
            assertEquals(setOf(contentId), storedIds(3))
            assertEquals(null, storedIds(1))
            assertTrue(remoteLoadWaits.isNotEmpty() && remoteLoadWaits.all { it == (3 to true) })
        } else {
            assertEquals(mapOf((1 to 1) to allProgressByProfile.getValue(3).single()), viewModel.state().episodeProgressMap)
        }
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        assertTrue("$itemType: profile 1 read: $reads", reads.none { it.first == 1 })
    }

    @Test
    fun `progress read for one profile never unmarks another profile's watched episodes`() =
        runTest(mainDispatcherRule.dispatcher) {
            mockkStatic(Dispatchers::class)
            ioOnTestDispatcher = true
            every { Dispatchers.IO } returns mainDispatcherRule.dispatcher
            ready.value = true
            val viewModel = viewModel("series", WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher))
            advanceUntilIdle()

            episodeProgress.getValue(1).value = mapOf((1 to 2) to completed(1, 2))
            activeProfileIds.value = 3
            advanceUntilIdle()

            assertEquals(setOf(1 to 1), viewModel.state().watchedEpisodes)
            assertEquals(mapOf((1 to 1) to completedS1E1), viewModel.state().episodeProgressMap)
            // Restore Dispatchers before coVerify so its coroutine calls aren't recorded on the static mock.
            restoreDispatchers()
            coVerify(exactly = 0) { watchedItemsPreferences.unmarkAsWatchedBatch(any(), any(), 3) }
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `the next-to-watch precompute waits for the resolved profile's own provider, not profile 1's`() =
        runTest(mainDispatcherRule.dispatcher) {
            activeProfileIds.value = 3; ready.value = true
            val profile3Loaded = MutableStateFlow(false)
            remoteLoadedByProfile[3] = profile3Loaded
            val viewModel = viewModel("series", WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher))
            advanceUntilIdle()
            val progressReadsBefore = reads.count { it == (3 to "progress") }

            profile3Loaded.value = true
            advanceUntilIdle()

            assertEquals(1, reads.count { it == (3 to "progress") } - progressReadsBefore)
            assertTrue(reads.none { it.first == 1 })
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `episode sources tag local marks and partial progress through a switch to an empty profile`() =
        runTest(mainDispatcherRule.dispatcher) {
            val partial = testWatchProgress(
                contentId, "series", "Show", "$contentId:1:2", 1, 2, position = 600_000L, duration = 1_200_000L
            )
            val progress = mapOf((1 to 2) to partial)
            episodeProgress.getValue(3).value = progress
            val sources = DetailEpisodeSources(profileManager, watchedItemsPreferences, watchProgressRepository)
            val marks = record(sources.watchedEpisodes(contentId))
            val positions = record(sources.episodeProgress(contentId))
            runCurrent()
            assertTrue(marks.isEmpty() && positions.isEmpty())

            activeProfileIds.value = 3
            ready.value = true
            runCurrent()
            assertEquals(listOf(ProfileScoped(3, setOf(1 to 1) to progress)), marks)
            assertEquals(listOf(ProfileScoped(3, progress)), positions)

            activeProfileIds.value = 1
            runCurrent()
            val empty = emptyMap<Pair<Int, Int>, WatchProgress>()
            assertEquals(ProfileScoped(1, emptySet<Pair<Int, Int>>() to empty), marks.last())
            assertEquals(ProfileScoped(1, empty), positions.last())
        }

    private fun <T> TestScope.record(source: Flow<T>): List<T> {
        val seen = mutableListOf<T>()
        backgroundScope.launch { source.collect { seen += it } }
        return seen
    }

    private var ioOnTestDispatcher = false

    @After
    fun restoreDispatchers() {
        if (ioOnTestDispatcher) unmockkStatic(Dispatchers::class)
        ioOnTestDispatcher = false
    }

    @Test
    fun `list picker opens before the memberships are loaded`() = runTest(mainDispatcherRule.dispatcher) {
        ready.value = true
        val membership = CompletableDeferred<ListMembershipSnapshot>()
        val library = pickerLibrary { membership.await() }
        val viewModel = viewModel("movie", WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher), library)
        advanceUntilIdle()

        viewModel.onEvent(MetaDetailsEvent.OnLibraryLongPress)
        runCurrent()
        assertTrue(viewModel.state().showListPicker)
        assertTrue(viewModel.state().pickerPending)
        assertEquals(mapOf("watchlist" to false), viewModel.state().pickerMembership)

        membership.complete(ListMembershipSnapshot(mapOf("watchlist" to true)))
        runCurrent()
        assertEquals(false, viewModel.state().pickerPending)
        assertEquals(mapOf("watchlist" to true), viewModel.state().pickerMembership)
        viewModel.viewModelScope.cancel()
    }

    @Test
    fun `list picker stays closed when dismissed while loading and closes when loading fails`() = runTest(mainDispatcherRule.dispatcher) {
        ready.value = true
        var membership = CompletableDeferred<ListMembershipSnapshot>()
        val library = pickerLibrary { membership.await() }
        val viewModel = viewModel("movie", WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher), library)
        advanceUntilIdle()

        viewModel.onEvent(MetaDetailsEvent.OnLibraryLongPress)
        runCurrent()
        viewModel.onEvent(MetaDetailsEvent.OnPickerDismiss)
        membership.complete(ListMembershipSnapshot(mapOf("watchlist" to true)))
        runCurrent()
        assertEquals(false, viewModel.state().showListPicker)

        membership = CompletableDeferred()
        viewModel.onEvent(MetaDetailsEvent.OnLibraryLongPress)
        runCurrent()
        assertTrue(viewModel.state().showListPicker)
        membership.completeExceptionally(IllegalStateException("offline"))
        runCurrent()
        assertEquals(false, viewModel.state().showListPicker)
        assertEquals("offline", viewModel.state().userMessage)
        viewModel.viewModelScope.cancel()
    }

    private fun pickerLibrary(membership: suspend () -> ListMembershipSnapshot) = mockk<LibraryRepository>(relaxed = true) {
        every { membershipListTabs } returns flowOf(
            listOf(LibraryListTab(key = "watchlist", title = "Watchlist", type = LibraryListTab.Type.WATCHLIST))
        )
        coEvery { getMembershipSnapshot(any()) } coAnswers { membership() }
    }

    private fun viewModel(
        itemType: String,
        holder: WatchedSeriesStateHolder,
        libraryRepository: LibraryRepository = mockk(relaxed = true)
    ): MetaDetailsViewModel {
        val series = itemType == "series"
        val episode = Video(
            "$contentId:1:1", "Episode 1", "2020-01-01T00:00:00.000Z", null,
            season = if (series) 1 else null, episode = if (series) 1 else null, overview = null
        )
        val meta = Meta(
            contentId, if (series) ContentType.SERIES else ContentType.fromString(itemType), itemType, "Show", null,
            PosterShape.POSTER, null, null, null, null, imdbRating = null, genres = emptyList(), runtime = null,
            director = emptyList(), cast = emptyList(), videos = listOf(episode), country = null, awards = null,
            language = null, links = emptyList()
        )
        return MetaDetailsViewModel(
            mockk(relaxed = true),
            mockk<MetaRepository>(relaxed = true) { every { getMetaFromAllAddons(any(), any()) } returns flowOf(NetworkResult.Success(meta)) },
            mockk<TmdbSettingsDataStore>(relaxed = true) { every { settings } returns MutableStateFlow(TmdbSettings()) },
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk<MDBListRepository>(relaxed = true) { every { isAvailable(any()) } returns false; every { cachedRatingsForMeta(any(), any(), any(), any()) } returns null },
            mockk<MDBListSettingsDataStore>(relaxed = true) { every { settings } returns flowOf(MDBListSettings()) },
            libraryRepository, watchProgressRepository, watchedItemsPreferences, mockk(relaxed = true), mockk(relaxed = true),
            mockk<TrailerPlayerPool>(relaxed = true) { every { peekHandoff(any()) } returns null },
            mockk<BackgroundTrailerController>(relaxed = true) { every { pendingTransfer(any()) } returns null },
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk<TraktSettingsDataStore>(relaxed = true) { every { watchProgressSource } returns MutableStateFlow(WatchProgressSource.NUVIO_SYNC) },
            mockk(relaxed = true),
            mockk<SimklAuthRepository>(relaxed = true) { every { state } returns MutableStateFlow(SimklAuthState()) },
            mockk(relaxed = true),
            mockk<WeTrakrAuthStore>(relaxed = true) { every { state } returns MutableStateFlow(WeTrakrAuthState(scope = WeTrakrAuthScope(1, 0))) },
            mockk<LayoutPreferenceDataStore>(relaxed = true) {
                every { preferExternalMetaAddonDetail } returns MutableStateFlow(false)
                every { showUnairedNextUp } returns MutableStateFlow(false)
                every { nextUpFromFurthestEpisode } returns MutableStateFlow(false)
            },
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), profileManager,
            mockk<MetaDetailsSessionState>(relaxed = true) { every { getNextToWatch(any(), any(), any(), any()) } returns null },
            holder, mockk(relaxed = true),
            mockk<SimklSyncRepository>(relaxed = true) { every { state } returns MutableStateFlow(SimklSyncState()) },
            mockk(relaxed = true), SavedStateHandle(mapOf("itemId" to contentId, "itemType" to itemType))
        )
    }

    private fun completed(season: Int?, episode: Int?) = testWatchProgress(
        contentId, "series", "Show", "$contentId:${season ?: 1}:${episode ?: 1}", season, episode,
        position = 100L, duration = 100L, lastWatched = 1_000L, progressPercent = 100f
    )

    private suspend fun storedIds(profileId: Int): Set<String>? = stores[profileId]?.data?.first()?.get(WATCHED_SERIES_IDS_KEY)

    @Suppress("UNCHECKED_CAST")
    private fun MetaDetailsViewModel.state(): MetaDetailsUiState {
        val field = MetaDetailsViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        return (field.get(this) as MutableStateFlow<MetaDetailsUiState>).value
    }
}
