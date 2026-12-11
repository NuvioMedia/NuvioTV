package com.nuvio.tv.ui.screens.detail

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.BackgroundTrailerController
import com.nuvio.tv.core.player.TrailerPlayerPool
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.data.repository.MDBListRepository
import com.nuvio.tv.data.simkl.SimklAuthRepository
import com.nuvio.tv.data.simkl.SimklAuthState
import com.nuvio.tv.data.simkl.SimklSyncRepository
import com.nuvio.tv.data.simkl.SimklSyncState
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Details opened before the active profile is resolved (e.g. restored after process death while profile 3
 * was active): until then the active profile is the default 1. The episodes, their progress and the
 * series badge must be profile 3's, and nothing may read profile 1's episode data on the way.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MetaDetailsViewModelProfileTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val contentId = "tt_show"
    private val idsKey = stringSetPreferencesKey("fully_watched_ids")
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(false)
    private val profileManager = mockk<ProfileManager>(relaxed = true) {
        every { activeProfileId } returns activeProfileIds
        every { activeProfileReady } returns ready
    }

    /** Every per-profile episode read: the profile it read and what it read. */
    private val reads: MutableList<Pair<Int, String>> = Collections.synchronizedList(mutableListOf())
    /** Each wait for a profile's remote progress load: the profile, and whether the active profile was resolved. */
    private val remoteLoadWaits: MutableList<Pair<Int, Boolean>> = Collections.synchronizedList(mutableListOf())
    /** Whether each profile's own progress provider has finished its first remote load. */
    private val remoteLoadedByProfile = ConcurrentHashMap<Int, MutableStateFlow<Boolean>>()

    private val completedS1E1 = completed(season = 1, episode = 1)
    private val episodeProgress = mapOf(
        1 to MutableStateFlow<Map<Pair<Int, Int>, WatchProgress>>(emptyMap()),
        3 to MutableStateFlow<Map<Pair<Int, Int>, WatchProgress>>(mapOf((1 to 1) to completedS1E1))
    )
    private val watchedEpisodes = mapOf(1 to emptySet(), 3 to setOf(1 to 1))
    /** What the active profile's `allProgress` holds, for the "other" type. */
    private val allProgressByProfile = mapOf(1 to emptyList(), 3 to listOf(completed(season = null, episode = null)))

    private val stores = ConcurrentHashMap<Int, DataStore<Preferences>>()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), "watched_series_cache") } answers {
            stores.computeIfAbsent(firstArg<Int>()) { TestPreferencesStore() }
        }
        every { isProfileDeleted(any()) } returns false
    }

    private val watchProgressRepository = mockk<WatchProgressRepository>(relaxed = true) {
        every { getAllEpisodeProgress(contentId, any<Int>()) } answers { episodeProgressOf(secondArg()) }
        every { getAllEpisodeProgress(contentId) } answers { episodeProgressOf(activeProfileIds.value) }
        every { allProgress } returns activeProfileIds.flatMapLatest { profileId ->
            reads += profileId to "allProgress"
            flowOf(allProgressByProfile.getValue(profileId))
        }
        // Profile 1 resolved to no provider, so the profile-blind signals read as resolved and loaded.
        every { progressProviderResolved } returns MutableStateFlow(true)
        every { observeRemoteProgressLoaded() } returns MutableStateFlow(true)
        every { observeRemoteProgressLoaded(any<Int>()) } answers {
            val profileId = firstArg<Int>()
            remoteLoadWaits += profileId to ready.value
            remoteLoadedByProfile.computeIfAbsent(profileId) { MutableStateFlow(true) }
        }
        every { activeProviderOwnsCompletedHistoryProjection() } returns true
        every { isWatchedByVideoId(any(), any()) } returns null
        every { getProgress(any()) } returns flowOf(null)
        every { continueWatching } returns flowOf(emptyList())
        every { observeWatchedMovieIds() } returns flowOf(emptySet())
    }

    private val watchedItemsPreferences = mockk<WatchedItemsPreferences>(relaxed = true) {
        every { getWatchedEpisodesForContent(contentId, any()) } answers {
            val profileId = secondArg<Int>()
            reads += profileId to "watched"
            flowOf(watchedEpisodes.getValue(profileId))
        }
        every { getWatchedEpisodesWithTimestamps(any()) } returns flowOf(emptyMap())
    }

    private fun episodeProgressOf(profileId: Int): Flow<Map<Pair<Int, Int>, WatchProgress>> {
        reads += profileId to "progress"
        return episodeProgress.getValue(profileId)
    }

    @Test
    fun `a series opened before the active profile is resolved shows and badges only the resolved profile's episodes`() =
        runTest(mainDispatcherRule.dispatcher) {
            val holder = WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher)
            val viewModel = viewModel("series", holder)
            advanceUntilIdle()
            assertEquals("episode data read before the active profile was resolved", emptyList<Any>(), reads.toList())

            activeProfileIds.value = 3
            ready.value = true
            advanceUntilIdle()

            assertEquals(setOf(1 to 1), viewModel.state().watchedEpisodes)
            assertEquals(mapOf((1 to 1) to completedS1E1), viewModel.state().episodeProgressMap)
            assertEquals(setOf(contentId), holder.fullyWatchedSeriesIds.value)
            assertEquals(setOf(contentId), storedIds(3))
            assertEquals(null, storedIds(1))
            assertTrue("profile 1's episode data was read: $reads", reads.none { it.first == 1 })
            assertTrue("the remote progress wait ran", remoteLoadWaits.isNotEmpty())
            assertTrue(
                "a remote progress wait was not for the resolved profile 3, after it was resolved: $remoteLoadWaits",
                remoteLoadWaits.all { it == (3 to true) }
            )
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `an other-type item opened before the active profile is resolved shows only the resolved profile's progress`() =
        runTest(mainDispatcherRule.dispatcher) {
            val holder = WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher)
            val viewModel = viewModel("other", holder)
            advanceUntilIdle()
            assertEquals("episode data read before the active profile was resolved", emptyList<Any>(), reads.toList())

            activeProfileIds.value = 3
            ready.value = true
            advanceUntilIdle()

            assertEquals(mapOf((1 to 1) to allProgressByProfile.getValue(3).single()), viewModel.state().episodeProgressMap)
            assertTrue("profile 1's episode data was read: $reads", reads.none { it.first == 1 })
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `progress read for one profile never unmarks another profile's watched episodes`() =
        runTest(mainDispatcherRule.dispatcher) {
            onTestDispatcherForIo()
            ready.value = true
            val holder = WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher)
            val viewModel = viewModel("series", holder)
            advanceUntilIdle()

            // Profile 1's progress changes as profile 3 becomes active. Profile 1's map does not have profile 3's
            // watched S1E1 as completed; it says nothing about profile 3's episodes.
            episodeProgress.getValue(1).value = mapOf((1 to 2) to completed(season = 1, episode = 2))
            activeProfileIds.value = 3
            advanceUntilIdle()

            assertEquals(setOf(1 to 1), viewModel.state().watchedEpisodes)
            // The re-check, on Dispatchers.IO, ran on the test dispatcher too: a wrong unmark has landed by now.
            // Dispatchers is restored first: coVerify would record its own coroutine's calls to the static mock.
            restoreDispatchers()
            coVerify(exactly = 0) { watchedItemsPreferences.unmarkAsWatchedBatch(any(), any(), 3) }
            viewModel.viewModelScope.cancel()
        }

    @Test
    fun `the next-to-watch precompute waits for the resolved profile's own provider, not profile 1's`() =
        runTest(mainDispatcherRule.dispatcher) {
            // Profile 3 is resolved and active. Its own provider has not finished its first remote load, while the
            // profile-blind signal, still on profile 1's provider (none), reads as loaded.
            activeProfileIds.value = 3
            ready.value = true
            val profile3Loaded = MutableStateFlow(false)
            remoteLoadedByProfile[3] = profile3Loaded
            val holder = WatchedSeriesStateHolder(factory, profileManager, mainDispatcherRule.dispatcher)
            val viewModel = viewModel("series", holder)
            advanceUntilIdle()
            val progressReadsBefore = reads.count { it == (3 to "progress") }

            profile3Loaded.value = true
            advanceUntilIdle()

            assertEquals(
                "the precompute did not read profile 3's progress exactly once, after its provider loaded: $reads",
                1,
                reads.count { it == (3 to "progress") } - progressReadsBefore
            )
            assertTrue("profile 1's episode data was read: $reads", reads.none { it.first == 1 })
            viewModel.viewModelScope.cancel()
        }

    /** Runs what the screen launches on Dispatchers.IO on the test dispatcher, so virtual time covers it. */
    private fun onTestDispatcherForIo() {
        mockkStatic(Dispatchers::class)
        ioOnTestDispatcher = true
        every { Dispatchers.IO } returns mainDispatcherRule.dispatcher
    }

    private var ioOnTestDispatcher = false

    @After
    fun restoreDispatchers() {
        if (ioOnTestDispatcher) unmockkStatic(Dispatchers::class)
        ioOnTestDispatcher = false
    }

    private fun TestScope.viewModel(itemType: String, holder: WatchedSeriesStateHolder): MetaDetailsViewModel {
        val meta = Meta(
            id = contentId,
            type = if (itemType == "series") ContentType.SERIES else ContentType.fromString(itemType),
            rawType = itemType,
            name = "Show",
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = null,
            imdbRating = null,
            genres = emptyList(),
            runtime = null,
            director = emptyList(),
            cast = emptyList(),
            videos = listOf(
                Video(
                    id = "$contentId:1:1",
                    title = "Episode 1",
                    released = "2020-01-01T00:00:00.000Z",
                    thumbnail = null,
                    season = if (itemType == "series") 1 else null,
                    episode = if (itemType == "series") 1 else null,
                    overview = null
                )
            ),
            country = null,
            awards = null,
            language = null,
            links = emptyList()
        )
        return MetaDetailsViewModel(
            context = mockk<Context>(relaxed = true),
            metaRepository = mockk<MetaRepository>(relaxed = true) {
                every { getMetaFromAllAddons(any(), any()) } returns flowOf(NetworkResult.Success(meta))
            },
            tmdbSettingsDataStore = mockk<TmdbSettingsDataStore>(relaxed = true) {
                every { settings } returns MutableStateFlow(TmdbSettings())
            },
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            imdbEpisodeRatingsRepository = mockk(relaxed = true),
            mdbListRepository = mockk<MDBListRepository>(relaxed = true) {
                every { isAvailable(any()) } returns false
                every { cachedRatingsForMeta(any(), any(), any(), any()) } returns null
            },
            mdbListSettingsDataStore = mockk<MDBListSettingsDataStore>(relaxed = true) {
                every { settings } returns flowOf(MDBListSettings())
            },
            libraryRepository = mockk(relaxed = true),
            watchProgressRepository = watchProgressRepository,
            watchedItemsPreferences = watchedItemsPreferences,
            trailerService = mockk(relaxed = true),
            trailerSettingsDataStore = mockk(relaxed = true),
            trailerPlayerPool = mockk<TrailerPlayerPool>(relaxed = true) {
                every { peekHandoff(any()) } returns null
            },
            backgroundTrailerController = mockk<BackgroundTrailerController>(relaxed = true) {
                every { pendingTransfer(any()) } returns null
            },
            traktAuthDataStore = mockk(relaxed = true),
            traktCommentsService = mockk(relaxed = true),
            traktRelatedService = mockk(relaxed = true),
            traktSettingsDataStore = mockk<TraktSettingsDataStore>(relaxed = true) {
                every { watchProgressSource } returns MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
            },
            simklRelatedService = mockk(relaxed = true),
            simklAuthRepository = mockk<SimklAuthRepository>(relaxed = true) {
                every { state } returns MutableStateFlow(SimklAuthState())
            },
            layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore>(relaxed = true) {
                every { preferExternalMetaAddonDetail } returns MutableStateFlow(false)
                every { showUnairedNextUp } returns MutableStateFlow(false)
                every { nextUpFromFurthestEpisode } returns MutableStateFlow(false)
            },
            episodeShuffleStore = mockk(relaxed = true),
            episodeShuffle = mockk(relaxed = true),
            playerSettingsDataStore = mockk(relaxed = true),
            profileManager = profileManager,
            metaDetailsSessionState = mockk<MetaDetailsSessionState>(relaxed = true) {
                every { getNextToWatch(any(), any(), any(), any()) } returns null
            },
            watchedSeriesStateHolder = holder,
            posterOptions = mockk(relaxed = true),
            simklSyncRepository = mockk<SimklSyncRepository>(relaxed = true) {
                every { state } returns MutableStateFlow(SimklSyncState())
            },
            simklTrackingHistoryWriter = mockk(relaxed = true),
            savedStateHandle = SavedStateHandle(mapOf("itemId" to contentId, "itemType" to itemType))
        )
    }

    private fun completed(season: Int?, episode: Int?) = WatchProgress(
        contentId = contentId,
        contentType = "series",
        name = "Show",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:${season ?: 1}:${episode ?: 1}",
        season = season,
        episode = episode,
        episodeTitle = null,
        position = 100L,
        duration = 100L,
        lastWatched = 1_000L,
        progressPercent = 100f
    )

    private suspend fun storedIds(profileId: Int): Set<String>? =
        stores[profileId]?.data?.first()?.get(idsKey)

    /** The screen's state before the episode-shuffle projection, which this test does not exercise. */
    @Suppress("UNCHECKED_CAST")
    private fun MetaDetailsViewModel.state(): MetaDetailsUiState {
        val field = MetaDetailsViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        return (field.get(this) as MutableStateFlow<MetaDetailsUiState>).value
    }
}
