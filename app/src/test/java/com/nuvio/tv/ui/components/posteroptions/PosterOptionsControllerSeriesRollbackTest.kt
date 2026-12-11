package com.nuvio.tv.ui.components.posteroptions

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The menu's series watched toggle, reverted after its remote change fails. */
@OptIn(ExperimentalCoroutinesApi::class)
class PosterOptionsControllerSeriesRollbackTest {
    private val idsKey = stringSetPreferencesKey("fully_watched_ids")

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `a failed series toggle reverts only its own id and keeps the ids loaded meanwhile`() = runTest {
        // Profile 1's saved badge ids; their load is still reading when the menu opens.
        val store = HeldFirstReadStore(preferencesOf(idsKey to setOf("tt_a", "tt_b"), intPreferencesKey("validation_reset_version") to 1))
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns store
            every { isProfileDeleted(any()) } returns false
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val holder = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
        // Marking the series watched reaches the add-on, which answers once [remoteAnswers] completes, without episodes.
        val remoteAnswers = CompletableDeferred<Unit>()
        val metaRepository = mockk<MetaRepository> {
            every { getMetaFromPrimaryAddon(any(), any()) } returns flow<NetworkResult<Meta>> { remoteAnswers.await() }
        }
        val controller = controller(holder, metaRepository)
        // The screen's scope. Unlike `backgroundScope`, its work counts as foreground for `advanceUntilIdle`.
        val screenScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controller.bind(screenScope)
        controller.show(series("tt_x"), addonBaseUrl = null)
        runCurrent()
        assertTrue("the saved ids are being read", store.firstReadStarted)

        controller.toggleSeriesWatched()
        runCurrent()
        assertEquals(setOf("tt_x"), holder.fullyWatchedSeriesIds.value)
        // The saved ids load while the remote change is pending.
        store.releaseFirstRead()
        runCurrent()
        assertEquals(setOf("tt_a", "tt_b", "tt_x"), holder.fullyWatchedSeriesIds.value)

        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("tt_a", "tt_b"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_b"), store.value[idsKey])
        screenScope.cancel()
    }

    @Test
    fun `a failed series toggle whose optimistic change matched the badge already reverts nothing`() = runTest {
        val store = HeldFirstReadStore(preferencesOf(idsKey to setOf("tt_a"), intPreferencesKey("validation_reset_version") to 1))
        store.releaseFirstRead()
        val factory = mockk<ProfileDataStoreFactory> {
            every { get(1, "watched_series_cache") } returns store
            every { isProfileDeleted(any()) } returns false
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileReady } returns MutableStateFlow(true)
        }
        val holder = WatchedSeriesStateHolder(factory, profileManager, StandardTestDispatcher(testScheduler))
        val remoteAnswers = CompletableDeferred<Unit>()
        val metaRepository = mockk<MetaRepository> {
            every { getMetaFromPrimaryAddon(any(), any()) } returns flow<NetworkResult<Meta>> { remoteAnswers.await() }
        }
        val controller = controller(holder, metaRepository)
        val screenScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controller.bind(screenScope)
        controller.show(series("tt_x"), addonBaseUrl = null)
        advanceUntilIdle()
        assertEquals(setOf("tt_a"), holder.fullyWatchedSeriesIds.value)

        // Home badges the series right before the menu's toggle, which still shows it unwatched: the toggle's
        // optimistic add changes nothing.
        holder.updateIds(1) { ids -> ids + "tt_x" }
        controller.toggleSeriesWatched()
        remoteAnswers.complete(Unit)
        advanceUntilIdle()

        // The failed toggle reverts nothing, so Home's badge stays.
        assertEquals(setOf("tt_a", "tt_x"), holder.fullyWatchedSeriesIds.value)
        assertEquals(setOf("tt_a", "tt_x"), store.value[idsKey])
        screenScope.cancel()
    }

    private fun controller(holder: WatchedSeriesStateHolder, metaRepository: MetaRepository): PosterOptionsController {
        val libraryRepository = mockk<LibraryRepository>(relaxed = true) {
            every { sourceMode } returns flowOf(LibrarySourceMode.LOCAL)
            every { listTabs } returns flowOf(emptyList())
            every { membershipListTabs } returns flowOf(emptyList())
            every { isInLibrary(any(), any()) } returns flowOf(false)
        }
        return PosterOptionsController(
            appContext = mockk<Context>(relaxed = true),
            libraryRepository = libraryRepository,
            watchProgressRepository = mockk<WatchProgressRepository>(relaxed = true),
            metaRepository = metaRepository,
            watchedSeriesStateHolder = holder,
            tmdbService = mockk<TmdbService>(relaxed = true)
        )
    }

    private fun series(id: String) = MetaPreview(
        id = id,
        type = ContentType.SERIES,
        rawType = "series",
        name = "Show",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )

    /** In-memory store whose first read returns what it held when it started, once [releaseFirstRead] runs. */
    private class HeldFirstReadStore(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        private val release = CompletableDeferred<Unit>()
        private var reads = 0
        var firstReadStarted = false
            private set

        val value: Preferences get() = state.value

        fun releaseFirstRead() {
            release.complete(Unit)
        }

        override val data: Flow<Preferences> = flow {
            val first = reads++ == 0
            val snapshot = state.value
            if (first) {
                firstReadStarted = true
                release.await()
            }
            emit(snapshot)
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }
}
