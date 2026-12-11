package com.nuvio.tv.ui.screens.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.EpisodeShuffleProfile
import com.nuvio.tv.data.local.EpisodeShuffleStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.MDBListSettingsDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.EpisodeShuffle
import com.nuvio.tv.domain.model.EpisodeShuffleSettings
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class HomeProfileSwitchIsolationTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val created = mutableListOf<HomeViewModel>()
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() = runBlocking {
        created.forEach { vm -> vm.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        created.clear()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
        HeroBackdropState.reset()
    }

    @Test
    fun `CW enrichment cache explicit profileId reads and writes stay isolated across active profile switches`() =
        runBlocking {
            val dir = Files.createTempDirectory("cw_profile_isolation").toFile().also { tempDirs += it }
            val activeProfile = MutableStateFlow(1)
            val context = mockk<Context>(relaxed = true) {
                every { filesDir } returns dir
            }
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileId } returns activeProfile
            }
            val cache = ContinueWatchingEnrichmentCache(context, profileManager)

            val p1InProgress = listOf(sampleInProgress("tt_p1", "Profile 1 Show"))
            val p1NextUp = listOf(sampleNextUp("tt_p1_next", "Profile 1 NextUp"))
            val p2InProgress = listOf(sampleInProgress("tt_p2", "Profile 2 Show"))

            // Switch active profile to 2 BEFORE writing profile 1's snapshot explicitly to profileId = 1.
            activeProfile.value = 2
            cache.saveInProgressSnapshot(p1InProgress, force = true, profileId = 1)
            cache.saveNextUpSnapshot(p1NextUp, force = true, profileId = 1)
            cache.saveInProgressSnapshot(p2InProgress, force = true, profileId = 2)

            assertEquals(p1InProgress, cache.getInProgressSnapshot(profileId = 1))
            assertEquals(p1NextUp, cache.getNextUpSnapshot(profileId = 1))
            assertEquals(p2InProgress, cache.getInProgressSnapshot(profileId = 2))
            assertEquals(emptyList<CachedNextUpItem>(), cache.getNextUpSnapshot(profileId = 2))
        }

    @Test
    fun `CW disk-snapshot restore in flight for profile 1 is cancelled on switch and never publishes`() =
        runTest(mainDispatcherRule.dispatcher) {
            val activeProfileReady = MutableStateFlow(true)
            val activeProfileId = MutableStateFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { this@mockk.activeProfileReady } returns activeProfileReady
                every { this@mockk.activeProfileId } returns activeProfileId
            }

            // Profile 1's disk read signals when it has started, then blocks until the test releases it.
            val p1ReadStarted = CompletableDeferred<Unit>()
            val p1ReadGate = CompletableDeferred<List<CachedInProgressItem>>()
            val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true) {
                every { cacheCleared } returns MutableStateFlow(0)
                coEvery { getInProgressSnapshot(1) } coAnswers {
                    p1ReadStarted.complete(Unit)
                    p1ReadGate.await()
                }
                coEvery { getNextUpSnapshot(1) } returns emptyList()
                coEvery { getInProgressSnapshot(2) } returns emptyList()
                coEvery { getNextUpSnapshot(2) } returns emptyList()
            }
            // Keep the CW pipeline parked before its own snapshot reads, so the restore job is the only
            // reader of the cache and the only code that can publish Continue Watching items here.
            val watchProgressRepository = defaultWatchProgressRepository(progressProviderResolved = false)

            val viewModel = newViewModel(
                profileManager = profileManager,
                cwEnrichmentCache = cwCache,
                watchProgressRepository = watchProgressRepository
            )
            val publishedCw = CopyOnWriteArrayList<List<ContinueWatchingItem>>()
            val resolvedFlags = CopyOnWriteArrayList<Boolean>()
            backgroundScope.launch {
                viewModel._uiState.collect { state ->
                    if (state.continueWatchingItems.isNotEmpty()) publishedCw += state.continueWatchingItems
                }
            }
            backgroundScope.launch { viewModel._initialCwResolved.collect { resolvedFlags += it } }
            try {
                runCurrent()
                // Init runs eagerly on the unconfined Main dispatcher: it starts profile 1's restore job,
                // then the initial watched-series load, then subscribes the profile collector without
                // suspending in between. Wait for the watched-series load to finish.
                val initialWatchedSeriesLoad = viewModel.initialWatchedSeriesLoadJob
                assertNotNull("init must start the watched-series load", initialWatchedSeriesLoad)
                awaitWithoutAdvancingVirtualTime { initialWatchedSeriesLoad!!.join() }
                assertFalse(initialWatchedSeriesLoad!!.isCancelled)

                // Profile 1's restore job is now inside getInProgressSnapshot(1).
                awaitWithoutAdvancingVirtualTime { p1ReadStarted.await() }
                val p1RestoreJob = viewModel.cwSnapshotRestoreJob
                assertNotNull("profile 1 restore job must be tracked", p1RestoreJob)
                assertTrue(p1RestoreJob!!.isActive)

                activeProfileId.value = 2
                runCurrent()
                // The profile collector handled the switch and started profile 2's restore.
                assertNotSame(p1RestoreJob, viewModel.cwSnapshotRestoreJob)

                // Release profile 1's stale read only after the switch.
                p1ReadGate.complete(listOf(sampleInProgress("tt_p1_stale", "Stale Profile 1")))
                awaitWithoutAdvancingVirtualTime { p1RestoreJob.join() }
                awaitWithoutAdvancingVirtualTime { viewModel.cwSnapshotRestoreJob?.join() }
                runCurrent()

                assertTrue("Profile switch must cancel profile 1's restore job", p1RestoreJob.isCancelled)
                assertTrue(
                    "Stale profile 1 CW snapshot must never be published",
                    publishedCw.isEmpty() && viewModel._uiState.value.continueWatchingItems.isEmpty()
                )
                assertFalse(
                    "Stale profile 1 CW snapshot must not mark Continue Watching resolved",
                    resolvedFlags.any { it }
                )
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `episode shuffle resets on profile switch and pairs profile 2 settings with profile 2 watched map`() =
        runTest(mainDispatcherRule.dispatcher) {
            val activeProfileId = MutableStateFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileReady } returns MutableStateFlow(false)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            // Start disabled so the first shuffle pass is built after shuffleComputeDispatcher is set.
            val profilesFlow = MutableStateFlow(EpisodeShuffleProfile(profileId = 1, available = false))
            // Profile 1 watched S1E1, profile 2 watched S1E2: the shuffle (includeWatched = false)
            // picks S1E2 for profile 1 and S1E1 for profile 2.
            val profile1Watched = listOf(WatchedItem("show1", "series", "Show 1", 1, 1, 100L))
            val profile2Watched = listOf(WatchedItem("show1", "series", "Show 1", 1, 2, 200L))
            val watchedItems = MutableStateFlow(profile1Watched)
            val watchProgressRepository = defaultWatchProgressRepository().also {
                every { it.watchedItems } returns watchedItems
            }
            val episodeShuffleStore = mockk<EpisodeShuffleStore>(relaxed = true) {
                every { profiles } returns profilesFlow
            }
            val viewModel = newViewModel(
                profileManager = profileManager,
                episodeShuffleStore = episodeShuffleStore,
                watchProgressRepository = watchProgressRepository
            )
            viewModel.shuffleComputeDispatcher = mainDispatcherRule.dispatcher
            try {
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

                val collectorJob = launch { viewModel.uiState.collect {} }
                runCurrent()
                assertFalse(viewModel.uiState.value.continueWatchingItems.single().shufflePlayback)

                profilesFlow.value = shuffleProfile(profileId = 1)
                runCurrent()

                // Under profile 1, shuffle projects unwatched S1E2.
                val profile1State = viewModel.uiState.value.continueWatchingItems.single() as ContinueWatchingItem.NextUp
                assertTrue(profile1State.shufflePlayback)
                assertEquals(2, profile1State.info.episode)

                // Switch to profile 2 BEFORE the shuffle store emits profile 2. Profile-scoped watched
                // items follow the active profile, as WatchProgressRepository.watchedItems does.
                activeProfileId.value = 2
                watchedItems.value = profile2Watched
                runCurrent()

                assertFalse(
                    "Shuffle must immediately reset to unshuffled when activeProfileId mismatches store profileId",
                    viewModel.uiState.value.continueWatchingItems.single().shufflePlayback
                )

                // Profile 2's settings arrive: they must be paired with profile 2's watched map.
                profilesFlow.value = shuffleProfile(profileId = 2)
                runCurrent()

                val profile2State = viewModel.uiState.value.continueWatchingItems.single() as ContinueWatchingItem.NextUp
                assertTrue(profile2State.shufflePlayback)
                assertEquals(
                    "Profile 2 shuffle must exclude profile 2's watched S1E2, not profile 1's S1E1",
                    1,
                    profile2State.info.episode
                )
                collectorJob.cancel()
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `Home session after a profile switch does not seed the hero with the previous profile's backdrop`() =
        runTest(mainDispatcherRule.dispatcher) {
            val profile1Backdrop = "https://image.example/profile1_hero_backdrop.jpg"
            val activeProfileId = MutableStateFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { this@mockk.activeProfileReady } returns MutableStateFlow(true)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            val profile1Home = newViewModel(profileManager = profileManager)
            runCurrent()
            // Profile 1's Modern hero displays its backdrop; Home -> Details -> Back keeps this
            // ViewModel, so the seed must survive while the session lives.
            HeroBackdropState.update(profile1Backdrop)
            runCurrent()
            assertEquals(profile1Backdrop, HeroBackdropState.lastDisplayedUrl)

            // Switching profile ends the nav session: profile 1's Home is cleared and profile 2's
            // Home starts with a new ViewModel before its hero composes and reads the seed.
            profile1Home.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            activeProfileId.value = 2
            newViewModel(profileManager = profileManager)
            runCurrent()

            assertEquals(null, HeroBackdropState.lastDisplayedUrl)
            assertEquals(null, HeroBackdropState.currentHeroBackdropUrl)
        }

    @Test
    fun `active profile change while Home's ViewModel lives drops the hero backdrop seed`() =
        runTest(mainDispatcherRule.dispatcher) {
            val profile2Backdrop = "https://image.example/profile2_hero_backdrop.jpg"
            val activeProfileId = MutableStateFlow(2)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { this@mockk.activeProfileReady } returns MutableStateFlow(true)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            val viewModel = newViewModel(profileManager = profileManager)
            try {
                runCurrent()
                // The profile collector is subscribed by now and must not drop a seed of the same profile.
                HeroBackdropState.update(profile2Backdrop)
                runCurrent()
                assertEquals(profile2Backdrop, HeroBackdropState.lastDisplayedUrl)

                // The active profile changes without ending the session, e.g. it was deleted on
                // another device and the sync fell back to profile 1.
                activeProfileId.value = 1
                runCurrent()

                assertEquals(null, HeroBackdropState.lastDisplayedUrl)
                assertEquals(null, HeroBackdropState.currentHeroBackdropUrl)
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    private fun shuffleProfile(profileId: Int) = EpisodeShuffleProfile(
        profileId = profileId,
        available = true,
        shows = mapOf("show1" to EpisodeShuffleSettings(enabled = true, includeWatched = false))
    )

    private fun awaitWithoutAdvancingVirtualTime(block: suspend () -> Unit) {
        runBlocking {
            withTimeout(5_000) { block() }
        }
    }

    private fun defaultWatchProgressRepository(
        progressProviderResolved: Boolean = true
    ): WatchProgressRepository = mockk(relaxed = true) {
        every { this@mockk.progressProviderResolved } returns MutableStateFlow(progressProviderResolved)
        every { observeRemoteProgressLoaded() } returns MutableStateFlow(true)
        every { watchedItems } returns MutableStateFlow(emptyList())
        every { allProgress } returns MutableStateFlow(emptyList())
        every { observeNextUpSeeds() } returns MutableStateFlow(emptyList())
        every { observeWatchedMovieIds() } returns MutableStateFlow(emptySet())
    }

    private fun sampleInProgress(contentId: String, name: String) = CachedInProgressItem(
        contentId = contentId,
        contentType = "movie",
        name = name,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = contentId,
        season = null,
        episode = null,
        episodeTitle = null,
        position = 30_000L,
        duration = 120_000L,
        lastWatched = 1_000L,
        progressPercent = 0.25f
    )

    private fun sampleNextUp(contentId: String, name: String) = CachedNextUpItem(
        contentId = contentId,
        contentType = "series",
        name = name,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:1:2",
        season = 1,
        episode = 2,
        episodeTitle = "Ep 2",
        episodeDescription = null,
        thumbnail = null,
        released = null,
        hasAired = true,
        airDateLabel = null,
        lastWatched = 1_000L,
        imdbRating = null,
        genres = emptyList(),
        releaseInfo = null,
        sortTimestamp = 1_000L
    )

    private fun newViewModel(
        profileManager: ProfileManager,
        cwEnrichmentCache: ContinueWatchingEnrichmentCache = mockk(relaxed = true) {
            every { cacheCleared } returns MutableStateFlow(0)
        },
        episodeShuffleStore: EpisodeShuffleStore = mockk(relaxed = true) {
            every { profiles } returns MutableStateFlow(EpisodeShuffleProfile(profileId = 1, available = false))
        },
        watchProgressRepository: WatchProgressRepository = defaultWatchProgressRepository()
    ): HomeViewModel {
        val dir = Files.createTempDirectory("home_profile_iso_ws").toFile().also { tempDirs += it }
        val storeContext = mockk<Context>(relaxed = true) {
            every { applicationContext } returns this
            every { filesDir } returns dir
        }
        val watchedSeriesHolder = WatchedSeriesStateHolder(
            com.nuvio.tv.data.local.ProfileDataStoreFactory(storeContext),
            profileManager
        )
        val layoutPrefs = mockk<LayoutPreferenceDataStore>(relaxed = true) {
            every { heroCatalogSelections } returns MutableStateFlow(emptyList())
            every { showUnairedNextUp } returns MutableStateFlow(true)
            every { showPremieresInCw } returns MutableStateFlow(false)
            every { continueWatchingSortMode } returns MutableStateFlow(ContinueWatchingSortMode.DEFAULT)
            every { nextUpFromFurthestEpisode } returns MutableStateFlow(false)
            every { detailImdbRatingsVisibility } returns MutableStateFlow(
                com.nuvio.tv.domain.model.DetailImdbRatingsVisibility.SHOW_ALL
            )
        }
        val traktPrefs = mockk<TraktSettingsDataStore>(relaxed = true) {
            every { watchProgressSource } returns MutableStateFlow(com.nuvio.tv.data.local.WatchProgressSource.NUVIO_SYNC)
            every { continueWatchingDaysCap } returns MutableStateFlow(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            every { dismissedNextUpKeys } returns MutableStateFlow(emptySet())
        }
        val addonRepository = mockk<com.nuvio.tv.domain.repository.AddonRepository>(relaxed = true) {
            every { getInstalledAddons() } returns MutableStateFlow(emptyList())
            every { installedAddonsLoaded } returns MutableStateFlow(true)
        }
        val serverCatalog = mockk<com.nuvio.tv.data.mediaserver.ServerCatalog>(relaxed = true) {
            every { addons } returns MutableStateFlow(emptyList())
        }
        val startupSyncService = mockk<com.nuvio.tv.core.sync.StartupSyncService>(relaxed = true) {
            every { manualAddonRefreshes } returns kotlinx.coroutines.flow.MutableSharedFlow()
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
        val calendarRepository = mockk<com.nuvio.tv.core.calendar.CalendarRepository>(relaxed = true) {
            every { premieres } returns flowOf(emptyList())
            every { premiereRefreshIds } returns flowOf(emptySet())
        }
        return HomeViewModel(
            appContext = mockk(relaxed = true),
            addonRepository = addonRepository,
            startupSyncService = startupSyncService,
            catalogRepository = mockk(relaxed = true),
            watchProgressRepository = watchProgressRepository,
            libraryRepository = libraryRepository,
            metaRepository = mockk(relaxed = true),
            episodeShuffleStore = episodeShuffleStore,
            episodeShuffle = EpisodeShuffle(),
            collectionsDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPrefs,
            playerSettingsDataStore = mockk(relaxed = true),
            tmdbSettingsDataStore = mockk(relaxed = true),
            mdbListSettingsDataStore = mockk(relaxed = true),
            traktSettingsDataStore = traktPrefs,
            authSessionNoticeDataStore = authSessionNoticeDataStore,
            tmdbService = mockk(relaxed = true),
            tmdbMetadataService = mockk(relaxed = true),
            mdbListRepository = mockk(relaxed = true),
            imdbEpisodeRatingsRepository = mockk(relaxed = true),
            trailerService = mockk(relaxed = true),
            watchedSeriesStateHolder = watchedSeriesHolder,
            cwEnrichmentCache = cwEnrichmentCache,
            profileManager = profileManager,
            tvRecommendationManager = mockk(relaxed = true),
            simklSyncRepository = simklSyncRepository,
            simklRewatchWriter = mockk(relaxed = true),
            serverCatalog = serverCatalog,
            calendarRepository = calendarRepository,
            trailerPlayerPool = mockk(relaxed = true),
            backgroundTrailerController = mockk(relaxed = true),
            metaPreviewEnricher = mockk(relaxed = true)
        ).also {
            it.startupGracePeriodActive = false
            it.currentTmdbSettings = TmdbSettings(enabled = false)
            created += it
        }
    }
}
