package com.nuvio.tv.ui.components.posteroptions

import android.util.Log
import com.nuvio.tv.core.network.NetworkResult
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
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.profileManagerMock
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PosterOptionsControllerSeriesRollbackTest {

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

    private data class Menu(
        val store: HookedPreferencesStore,
        val holder: WatchedSeriesStateHolder,
        val controller: PosterOptionsController,
        val remoteAnswers: CompletableDeferred<Unit>,
        val screenScope: CoroutineScope
    )

    private fun TestScope.openMenu(vararg savedIds: String, holdLoad: Boolean): Menu {
        val store = HookedPreferencesStore(savedWatchedPrefs(savedIds.toSet()), holdFirstRead = holdLoad)
        val holder = WatchedSeriesStateHolder(watchedSeriesFactory(mutableMapOf(1 to store)), profileManagerMock(), StandardTestDispatcher(testScheduler))
        val remoteAnswers = CompletableDeferred<Unit>()
        val metaRepository = mockk<MetaRepository> { every { getMetaFromPrimaryAddon(any(), any()) } returns flow<NetworkResult<Meta>> { remoteAnswers.await() } }
        val libraryRepository = mockk<LibraryRepository>(relaxed = true) {
            every { sourceMode } returns flowOf(LibrarySourceMode.LOCAL)
            every { listTabs } returns flowOf(emptyList())
            every { membershipListTabs } returns flowOf(emptyList())
            every { isInLibrary(any(), any()) } returns flowOf(false)
        }
        val controller = PosterOptionsController(mockk(relaxed = true), libraryRepository, mockk(relaxed = true), metaRepository, holder, mockk(relaxed = true))
        val screenScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controller.bind(screenScope)
        controller.show(MetaPreview("tt_x", ContentType.SERIES, "series", "Show", null, PosterShape.POSTER, null, null, null, null, null, emptyList()), null)
        return Menu(store, holder, controller, remoteAnswers, screenScope)
    }
}
