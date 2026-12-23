package com.nuvio.tv.ui.components.posteroptions

import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.HookedPreferencesStore
import com.nuvio.tv.data.local.WATCHED_SERIES_IDS_KEY
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.local.savedWatchedPrefs
import com.nuvio.tv.data.local.watchedSeriesFactory
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.profileManagerMock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PosterOptionsControllerSeriesRollbackTest {

    private val activeProfile = MutableStateFlow(1)
    private val tmdb = mockk<TmdbService>(relaxed = true)
    private val watch = mockk<WatchProgressRepository>(relaxed = true)
    private val item = MetaPreview("tt_x", ContentType.SERIES, "series", "Show", null, PosterShape.POSTER, null, null, null, null, null, emptyList())

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
    }

    @After
    fun tearDown() { unmockkStatic(Log::class) }

    @Test
    fun `a failed series toggle reverts only its own id and keeps the ids loaded meanwhile`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_a", "tt_b", holdLoad = true)
        runCurrent()
        assertTrue(store.reads > 0)

        controller.toggleSeriesWatched()
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        store.releaseFirstRead()
        runCurrent()
        assertEquals(setOf("tt_a", "tt_b", "tt_x"), holder.fullyWatchedSeriesIds.value)

        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_b"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_b"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a failed series toggle whose optimistic change matched the badge already reverts nothing`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_a", holdLoad = false)
        advanceUntilIdle()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)

        holder.updateIds(1) { it + "tt_x" }
        controller.toggleSeriesWatched()
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a failed toggle before the holder load keeps an existing persisted badge`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_x", holdLoad = true)
        runCurrent()
        assertTrue(store.reads > 0)

        assertFalse(controller.state.value.isWatched)
        controller.toggleSeriesWatched()
        controller.dismiss()
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(0, store.updates)

        store.releaseFirstRead()
        runCurrent()
        // No episodes are returned. The failed mark must reveal the saved badge.
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { watch.removeFromHistory(any(), any(), any(), any()) }
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_x"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a mark survives dismissal and does not target a replacement dialog or reverse direction`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_x", holdLoad = true, withEpisode = true)
        runCurrent()
        assertFalse(controller.state.value.isWatched)
        controller.toggleSeriesWatched()
        controller.dismiss()
        controller.show(item.copy(id = "tt_new"), null)
        store.releaseFirstRead()
        runCurrent()
        assertEquals("tt_new", controller.state.value.target?.id)
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { watch.markAsCompletedBatch(match { it.single().contentId == "tt_x" }) }
        coVerify(exactly = 0) { watch.removeFromHistoryBatch(any(), any(), any()) }
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_x"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a successful unmark after dismissal removes only the clicked series`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_x", "tt_a", holdLoad = false, withEpisode = true)
        runCurrent()
        assertTrue(controller.state.value.isWatched)
        controller.toggleSeriesWatched()
        controller.dismiss()
        runCurrent()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_x", "tt_a"), store.value[WATCHED_SERIES_IDS_KEY])
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { watch.removeFromHistoryBatch("tt_x", any(), any()) }
        assertEquals(setOf("tt_a"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a switch during metadata loading drops the mark and its preview`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_a", holdLoad = false, withEpisode = true)
        runCurrent()
        controller.toggleSeriesWatched()
        runCurrent()
        activeProfile.value = 2
        runCurrent()
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 0) { watch.markAsCompletedBatch(any()) }
        assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a"), store.value[WATCHED_SERIES_IDS_KEY])
        assertFalse(controller.state.value.isWatchedPending)
        screenScope.cancel()
    }

    @Test
    fun `cancelling the screen before the job starts releases the preview`() = runTest {
        val (store, holder, controller, _, screenScope) = openMenu("tt_a", holdLoad = false)
        runCurrent()
        controller.toggleSeriesWatched()
        assertTrue("tt_x" in holder.fullyWatchedSeriesIds.value)
        screenScope.cancel()
        runCurrent()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)
        assertEquals(0, store.updates)
    }

    @Test
    fun `reopening a series during the write keeps the action disabled until completion`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu("tt_a", holdLoad = false, withEpisode = true)
        val write = CompletableDeferred<Unit>()
        coEvery { watch.markAsCompletedBatch(any()) } coAnswers { write.await() }
        runCurrent()
        controller.toggleSeriesWatched()
        runCurrent()
        assertTrue(controller.state.value.isWatchedPending)
        controller.dismiss()
        assertFalse(controller.state.value.isWatchedPending)
        remoteAnswers.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { watch.markAsCompletedBatch(any()) }

        controller.show(item, null)
        runCurrent()
        assertTrue(controller.state.value.isWatchedPending)
        assertTrue(controller.state.value.isWatched)
        assertEquals(setOf("tt_a"), holder.confirmedSeriesIds.value)
        controller.toggleSeriesWatched()
        runCurrent()
        coVerify(exactly = 0) { watch.removeFromHistoryBatch(any(), any(), any()) }

        write.complete(Unit)
        advanceUntilIdle()
        assertFalse(controller.state.value.isWatchedPending)
        assertEquals(setOf("tt_a", "tt_x"), holder.confirmedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    @Test
    fun `a TMDB lookup that succeeds on retry commits both ids for the clicked series`() = runTest {
        val (store, holder, controller, remoteAnswers, screenScope) = openMenu(holdLoad = false, withEpisode = true)
        runCurrent()
        coEvery { tmdb.tmdbToImdb(123, "tv") } returnsMany listOf(null, "tt_x")
        controller.show(item.copy(id = "tmdb:123"), null)
        runCurrent()
        assertEquals("tmdb:123", controller.state.value.target?.id)
        controller.toggleSeriesWatched()
        controller.dismiss()
        remoteAnswers.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { watch.markAsCompletedBatch(match { it.single().contentId == "tt_x" }) }
        assertEquals(setOf("tmdb:123", "tt_x"), holder.confirmedSeriesIds.value)
        assertEquals(holder.confirmedSeriesIds.value, store.value[WATCHED_SERIES_IDS_KEY])

        // When the lookup now succeeds at show time, the original TMDB id still needs clearing.
        controller.show(item.copy(id = "tmdb:123"), null)
        runCurrent()
        assertEquals("tt_x", controller.state.value.target?.id)
        assertTrue(controller.state.value.isWatched)
        controller.toggleSeriesWatched()
        controller.dismiss()
        advanceUntilIdle()
        coVerify(exactly = 1) { watch.removeFromHistoryBatch("tt_x", any(), any()) }
        assertEquals(emptySet<String>(), holder.confirmedSeriesIds.value)
        assertEquals(emptySet<String>(), store.value[WATCHED_SERIES_IDS_KEY])
        screenScope.cancel()
    }

    private data class Menu(
        val store: HookedPreferencesStore,
        val holder: WatchedSeriesStateHolder,
        val controller: PosterOptionsController,
        val remoteAnswers: CompletableDeferred<Unit>,
        val screenScope: CoroutineScope
    )

    private fun TestScope.openMenu(vararg savedIds: String, holdLoad: Boolean, withEpisode: Boolean = false): Menu {
        val store = HookedPreferencesStore(savedWatchedPrefs(savedIds.toSet()), holdFirstRead = holdLoad)
        val holder = WatchedSeriesStateHolder(watchedSeriesFactory(mutableMapOf(1 to store)), profileManagerMock(activeProfile), StandardTestDispatcher(testScheduler))
        val remoteAnswers = CompletableDeferred<Unit>()
        val metaRepository = mockk<MetaRepository> {
            every { getMetaFromPrimaryAddon(any(), any()) } returns flow<NetworkResult<Meta>> {
                remoteAnswers.await()
                if (withEpisode) {
                    val video = Video("tt_x:1:1", "Pilot", null, null, season = 1, episode = 1, overview = null)
                    emit(NetworkResult.Success(mockk<Meta> { every { videos } returns listOf(video) }))
                }
            }
        }
        val libraryRepository = mockk<LibraryRepository>(relaxed = true) {
            every { sourceMode } returns flowOf(LibrarySourceMode.LOCAL)
            every { listTabs } returns flowOf(emptyList())
            every { membershipListTabs } returns flowOf(emptyList())
            every { isInLibrary(any(), any()) } returns flowOf(false)
        }
        val controller = PosterOptionsController(mockk(relaxed = true), libraryRepository, watch, metaRepository, holder, tmdb)
        val screenScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controller.bind(screenScope)
        controller.show(item, null)
        return Menu(store, holder, controller, remoteAnswers, screenScope)
    }
}
