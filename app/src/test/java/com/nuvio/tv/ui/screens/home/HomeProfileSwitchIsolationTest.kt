package com.nuvio.tv.ui.screens.home

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.CachedPremiereEnrichment
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.EpisodeShuffleProfile
import com.nuvio.tv.data.local.EpisodeShuffleStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.local.WatchedSeriesStateHolder
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.EpisodeShuffle
import com.nuvio.tv.domain.model.EpisodeShuffleSettings
import com.nuvio.tv.domain.model.TmdbSettings
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.navigation.NavSessionViewModelStoreHolder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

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
    fun `CW enrichment cache keys its in-memory snapshot on the written profile, not the active one`() =
        runBlocking {
            val dir = Files.createTempDirectory("cw_profile_isolation").toFile().also { tempDirs += it }
            val activeProfile = MutableStateFlow(1)
            val cache = ContinueWatchingEnrichmentCache(cacheContext(dir), cacheProfileManager(activeProfile))

            val p1InProgress = listOf(sampleInProgress("tt_p1", "Profile 1 Show"))
            val p1NextUp = listOf(sampleNextUp("tt_p1_next", "Profile 1 NextUp"))
            val p2InProgress = listOf(sampleInProgress("tt_p2", "Profile 2 Show"))

            // Profile 2 is active and has its own snapshot. Profile 1's snapshot is then written
            // explicitly while profile 2 stays active.
            activeProfile.value = 2
            cache.saveInProgressSnapshot(p2InProgress, force = true, profileId = 2)
            cache.saveInProgressSnapshot(p1InProgress, force = true, profileId = 1)
            cache.saveNextUpSnapshot(p1NextUp, force = true, profileId = 1)

            // Both files have the same length; giving them the same timestamp too leaves only the
            // profile key to tell the in-memory copy (profile 1's rows) apart from profile 2's file.
            val cwDir = File(dir, "cw_enrichment")
            assertEquals(File(cwDir, "inprogress_1.json").length(), File(cwDir, "inprogress_2.json").length())
            assertTrue(File(cwDir, "inprogress_2.json").setLastModified(File(cwDir, "inprogress_1.json").lastModified()))

            assertEquals(p2InProgress, cache.getInProgressSnapshot(profileId = 2))
            assertEquals(p1InProgress, cache.getInProgressSnapshot(profileId = 1))
            assertEquals(p1NextUp, cache.getNextUpSnapshot(profileId = 1))
            assertEquals(emptyList<CachedNextUpItem>(), cache.getNextUpSnapshot(profileId = 2))
        }

    @Test
    fun `no-next-up seeds and premiere enrichments are saved to and read from the named profile while another is active`() =
        runBlocking {
            val dir = Files.createTempDirectory("cw_seed_isolation").toFile().also { tempDirs += it }
            // The switch to profile 2 has landed by the time profile 1's writes reach the cache.
            val cache = ContinueWatchingEnrichmentCache(cacheContext(dir), cacheProfileManager(MutableStateFlow(2)))
            val p1Seeds = mapOf("tt_p1|1|3" to 9_999_999L)
            val p1Premieres = listOf(CachedPremiereEnrichment(key = "tt_p1|tt_p1:1:1", episodeTitle = "Pilot"))

            cache.saveNoNextUpSeeds(p1Seeds, profileId = 1)
            cache.savePremiereEnrichments(p1Premieres, profileId = 1)

            val cwDir = File(dir, "cw_enrichment")
            assertFalse(File(cwDir, "nonextup_2.json").exists())
            assertFalse(File(cwDir, "premieres_2.json").exists())
            assertEquals(emptyMap<String, Long>(), cache.getNoNextUpSeeds(profileId = 2))
            assertEquals(emptyList<CachedPremiereEnrichment>(), cache.getPremiereEnrichments(profileId = 2))
            assertEquals(p1Seeds, cache.getNoNextUpSeeds(profileId = 1))
            assertEquals(p1Premieres, cache.getPremiereEnrichments(profileId = 1))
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
    fun `CW disk-snapshot restore publishes nothing once another profile is active, before Home's switch handler runs`() =
        runTest(mainDispatcherRule.dispatcher) {
            val activeProfileId = QueuedSwitchProfileFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileReady } returns MutableStateFlow(true)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            // Profile 1's restore passes its first profile check, then the switch to profile 2 lands
            // while it reads the dismissed Next Up keys. Home's collector has not been told yet (on a
            // device it is queued on the main thread behind the restore's publish), so the restore is
            // not cancelled: only its own profile checks can keep profile 1's rows off profile 2.
            val switchOnDismissedKeysRead = AtomicBoolean(true)
            val dismissedKeys = flow {
                if (switchOnDismissedKeysRead.getAndSet(false)) activeProfileId.switchTo(2)
                emit(emptySet<String>())
            }
            val cwCache = mockk<ContinueWatchingEnrichmentCache>(relaxed = true) {
                every { cacheCleared } returns MutableStateFlow(0)
                coEvery { getInProgressSnapshot(1) } returns listOf(sampleInProgress("tt_p1_stale", "Stale Profile 1"))
                coEvery { getNextUpSnapshot(1) } returns emptyList()
                coEvery { getInProgressSnapshot(2) } returns emptyList()
                coEvery { getNextUpSnapshot(2) } returns emptyList()
            }
            val viewModel = newViewModel(
                profileManager = profileManager,
                cwEnrichmentCache = cwCache,
                // The CW pipeline stays parked, so the restore is the only code that can publish rows.
                watchProgressRepository = defaultWatchProgressRepository(progressProviderResolved = false),
                dismissedNextUpKeys = dismissedKeys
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
                val p1RestoreJob = viewModel.cwSnapshotRestoreJob
                assertNotNull("profile 1 restore job must be tracked", p1RestoreJob)
                awaitWithoutAdvancingVirtualTime { p1RestoreJob!!.join() }
                runCurrent()

                assertFalse("the restore must have read the dismissed keys", switchOnDismissedKeysRead.get())
                assertFalse("Home has not been told of the switch yet", p1RestoreJob!!.isCancelled)
                assertTrue(
                    "Profile 1's restored rows must not be published once profile 2 is active",
                    publishedCw.isEmpty() && viewModel._uiState.value.continueWatchingItems.isEmpty()
                )
                assertFalse(resolvedFlags.any { it })

                // Home's collector now handles the switch and restores profile 2, which has no rows.
                activeProfileId.deliver()
                runCurrent()
                awaitWithoutAdvancingVirtualTime { viewModel.cwSnapshotRestoreJob?.join() }
                runCurrent()
                assertNotSame(p1RestoreJob, viewModel.cwSnapshotRestoreJob)
                assertTrue(publishedCw.isEmpty() && viewModel._uiState.value.continueWatchingItems.isEmpty())
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `profile switch clears the previous profile's Upcoming row with its Continue Watching row`() =
        runTest(mainDispatcherRule.dispatcher) {
            val activeProfileId = MutableStateFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileReady } returns MutableStateFlow(true)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            val viewModel = newViewModel(
                profileManager = profileManager,
                cwEnrichmentCache = emptyCwCache(),
                watchProgressRepository = defaultWatchProgressRepository(progressProviderResolved = false)
            )
            try {
                runCurrent()
                val upcoming = ContinueWatchingItem.NextUp(
                    sampleNextUpInfo("tt_p1_upcoming", "Profile 1 Upcoming").copy(hasAired = false, airDateLabel = "Fri")
                )
                viewModel._uiState.update {
                    it.copy(
                        continueWatchingItems = listOf(ContinueWatchingItem.NextUp(sampleNextUpInfo("tt_p1_next", "Profile 1 Next"))),
                        upcomingItems = listOf(upcoming)
                    )
                }

                activeProfileId.value = 2
                runCurrent()

                assertEquals(emptyList<ContinueWatchingItem>(), viewModel._uiState.value.continueWatchingItems)
                assertEquals(
                    "Profile 1's Upcoming row must not stay on profile 2's Home",
                    emptyList<ContinueWatchingItem>(),
                    viewModel._uiState.value.upcomingItems
                )
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `CW pipeline cancelled by a profile switch while reading its no-next-up seeds publishes nothing`() =
        runTest(mainDispatcherRule.dispatcher) {
            val activeProfileId = MutableStateFlow(1)
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileReady } returns MutableStateFlow(true)
                every { this@mockk.activeProfileId } returns activeProfileId
            }
            val seedsReadStarted = CompletableDeferred<Unit>()
            val seedsReadGate = CompletableDeferred<Map<String, Long>>()
            val cwCache = emptyCwCache().also {
                coEvery { it.getNoNextUpSeeds(1) } coAnswers {
                    seedsReadStarted.complete(Unit)
                    seedsReadGate.await()
                }
                coEvery { it.getNoNextUpSeeds(2) } returns emptyMap()
            }
            val progress = MutableStateFlow(listOf(sampleMovieProgress("tt_p1_movie", "Profile 1 Movie")))
            val watchProgressRepository = defaultWatchProgressRepository().also {
                every { it.allProgress } returns progress
                every { it.activeProviderContinueWatchingCutoffEpochMs(any(), any()) } returns null
            }
            val viewModel = newViewModel(
                profileManager = profileManager,
                cwEnrichmentCache = cwCache,
                watchProgressRepository = watchProgressRepository
            )
            try {
                runCurrent()
                // Profile 1's pipeline cycle is inside its seed read, before it renders anything.
                awaitWithoutAdvancingVirtualTime { seedsReadStarted.await() }
                assertTrue(viewModel._uiState.value.continueWatchingItems.isEmpty())

                // The switch cancels profile 1's cycle. Profile 2 has no progress.
                activeProfileId.value = 2
                progress.value = emptyList()
                runCurrent()
                seedsReadGate.complete(emptyMap())
                runCurrent()

                assertTrue(
                    "A cycle cancelled by the switch must not publish profile 1's rows on profile 2",
                    viewModel._uiState.value.continueWatchingItems.none { it.contentId() == "tt_p1_movie" }
                )
                assertFalse(viewModel._initialCwResolved.value)
                assertNotEquals(
                    "A cancelled cycle must not claim the no-next-up seeds for profile 1",
                    1,
                    viewModel.cwNoNextUpSeedsProfileId
                )
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    @Test
    fun `every Continue Watching cache and badge write Home makes names the profile it was computed for`() =
        runTest(mainDispatcherRule.dispatcher) {
            // Home runs profile 1. The cache and the watched-series holder already see profile 2 as
            // active: the switch has landed between a writer's profile check and its write reaching
            // them, as when the user switches while a write is on its way. A cache write that does
            // not name its profile lands in a *_2.json file, and a badge write that does not name it
            // is taken as profile 2's; the test fails if any of them does.
            val dir = Files.createTempDirectory("cw_write_pinning").toFile().also { tempDirs += it }
            val cache = ContinueWatchingEnrichmentCache(cacheContext(dir), cacheProfileManager(MutableStateFlow(2)))
            var cacheClockMs = 1_000_000L
            cache.nowMs = { cacheClockMs }
            val cwDir = File(dir, "cw_enrichment")
            val holderProfiles = cacheProfileManager(MutableStateFlow(2))
            val profileManager = mockk<ProfileManager>(relaxed = true) {
                every { activeProfileReady } returns MutableStateFlow(true)
                every { activeProfileId } returns MutableStateFlow(1)
            }
            val progressProviderResolved = MutableStateFlow(false)
            val progressBatchSaved = CompletableDeferred<Unit>()
            val watchProgressRepository = defaultWatchProgressRepository().also {
                every { it.progressProviderResolved } returns progressProviderResolved
                every { it.allProgress } returns MutableStateFlow(listOf(sampleMovieProgress("tt_movie", "Movie")))
                every { it.observeNextUpSeeds() } returns MutableStateFlow(listOf(sampleFinishedEpisode("tt_show", "Show")))
                every { it.activeProviderContinueWatchingCutoffEpochMs(any(), any()) } returns null
                every { it.shouldUseAsNextUpSeed(any(), any()) } returns true
                coEvery { it.prepareNextUpSeed(any()) } answers { firstArg() }
                // Every aired episode of the series is watched, so the badge pass marks it fully watched.
                coEvery { it.getWatchedShowEpisodes() } returns mapOf("tt_show" to setOf(1 to 1))
                coEvery { it.getShowIdSiblings() } returns emptyMap()
                coEvery { it.saveProgressBatch(any(), any(), any()) } coAnswers {
                    progressBatchSaved.complete(Unit)
                    Unit
                }
            }
            val watchProgressSource = MutableStateFlow(WatchProgressSource.NUVIO_SYNC)
            val viewModel = newViewModel(
                profileManager = profileManager,
                cwEnrichmentCache = cache,
                watchProgressRepository = watchProgressRepository,
                watchProgressSource = watchProgressSource,
                watchedSeriesProfileManager = holderProfiles
            )
            try {
                runCurrent()

                // 1. A progress source change clears profile 1's snapshots (HomeViewModel's source observer).
                watchProgressSource.value = WatchProgressSource.TRAKT
                pumpUntil { cache.snapshotVersion.value >= 2 }
                assertEquals(2, cache.snapshotVersion.value)
                // The cache skips a non-forced write within 1 s of the last one; move its clock past
                // that so the pipeline's early in-progress save below is written, not throttled.
                cacheClockMs += 1_100L

                // 2. Profile 1's CW pipeline: the early in-progress save, the no-next-up seeds of a series
                //    with no episode after the one watched, the lightweight snapshot, and the enriched
                //    snapshot plus progress metadata once enrichment renamed the movie.
                viewModel.cwMetaCache["movie:tt_movie"] = sampleMeta("tt_movie", "Movie (enriched)")
                viewModel.cwMetaCache["series:tt_show"] = sampleMeta(
                    "tt_show",
                    "Show",
                    videos = listOf(CwVideoSummary("tt_show:1:1", "Ep 1", "2020-01-01", null, 1, 1, "Desc 1", true))
                )
                progressProviderResolved.value = true
                pumpUntil { progressBatchSaved.isCompleted }
                pumpUntil(steps = 5) { false }
                assertTrue("the enriched movie's metadata must be persisted", progressBatchSaved.isCompleted)

                // 3. The older Next Up reconciliation's snapshot.
                viewModel.applyConclusiveOlderNextUpResults(
                    resolvedItems = listOf(ContinueWatchingItem.NextUp(sampleNextUpInfo("tt_older", "Older Show"))),
                    conclusivelyProcessedContentIds = setOf("tt_older"),
                    completedSeedsByContent = emptyMap(),
                    nextUpFromFurthestEpisode = false,
                    dismissedNextUpKeys = emptySet(),
                    sortMode = ContinueWatchingSortMode.DEFAULT,
                    pipelineProfileId = 1,
                    persistSnapshot = true
                )

                val profile2Files = cwDir.list().orEmpty().filter { it.endsWith("_2.json") }.sorted()
                assertEquals("No write may land in profile 2's files", emptyList<String>(), profile2Files)
                assertTrue(File(cwDir, "nonextup_1.json").readText().contains("tt_show"))
                assertTrue(File(cwDir, "inprogress_1.json").readText().contains("tt_movie"))
                assertTrue(File(cwDir, "nextup_1.json").readText().contains("tt_older"))
                coVerify(atLeast = 1) { watchProgressRepository.saveProgressBatch(any(), false, 1) }
                coVerify(exactly = 0) { watchProgressRepository.saveProgressBatch(any(), any(), neq(1)) }
                // The no-next-up validation and the fully-watched badge name profile 1, which the holder
                // no longer takes; written for the active profile, they would have become profile 2's.
                val holder = viewModel.watchedSeriesStateHolder
                assertFalse("tt_show's validation must not be written as profile 2's", holder.hasBeenValidated("tt_show"))
                assertEquals(emptySet<String>(), holder.fullyWatchedSeriesIds.value)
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
    fun `ending the nav session drops the hero backdrop seed`() {
        // A profile switch takes the main UI out of composition, which ends the nav session. The
        // next session's Home must not be seeded with this session's backdrop.
        HeroBackdropState.update("https://image.example/session_hero_backdrop.jpg")
        val session = NavSessionViewModelStoreHolder()
        session.viewModelStore

        session.endSession()

        assertEquals(null, HeroBackdropState.lastDisplayedUrl)
        assertEquals(null, HeroBackdropState.currentHeroBackdropUrl)
    }

    @Test
    fun `backstop - active profile change while Home's ViewModel lives drops the hero backdrop seed`() =
        runTest(mainDispatcherRule.dispatcher) {
            // The app tears Home down on a profile switch, so this ViewModel normally never sees the
            // change. The collector's reset is a backstop for a change it does see, e.g. a profile
            // deleted on another device while Home is open.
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

                activeProfileId.value = 1
                runCurrent()

                assertEquals(null, HeroBackdropState.lastDisplayedUrl)
                assertEquals(null, HeroBackdropState.currentHeroBackdropUrl)
            } finally {
                viewModel.viewModelScope.coroutineContext[Job]?.cancelAndJoin()
            }
        }

    /**
     * Active profile whose new value is readable before Home's collector is told of it, as on a device
     * when the switch is still queued on the main thread behind other work. [deliver] tells collectors.
     */
    private class QueuedSwitchProfileFlow(initial: Int) : StateFlow<Int> {
        private val delivered = MutableStateFlow(initial)

        @Volatile
        private var current = initial

        override val value: Int get() = current
        override val replayCache: List<Int> get() = listOf(current)

        override suspend fun collect(collector: FlowCollector<Int>): Nothing = delivered.collect(collector)

        fun switchTo(profileId: Int) {
            current = profileId
        }

        fun deliver() {
            delivered.value = current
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

    /**
     * The pipeline hops to real IO threads, so virtual time is advanced in small steps while they run,
     * until [done] or [steps] steps (at least 8 s of real time with the default) have passed.
     */
    private fun TestScope.pumpUntil(steps: Int = 400, done: () -> Boolean) {
        repeat(steps) {
            if (done()) return
            advanceTimeBy(100)
            runCurrent()
            Thread.sleep(20)
        }
    }

    private fun cacheContext(dir: File): Context = mockk(relaxed = true) {
        every { filesDir } returns dir
    }

    private fun cacheProfileManager(activeProfileId: MutableStateFlow<Int>): ProfileManager = mockk(relaxed = true) {
        every { this@mockk.activeProfileId } returns activeProfileId
    }

    private fun emptyCwCache(): ContinueWatchingEnrichmentCache = mockk(relaxed = true) {
        every { cacheCleared } returns MutableStateFlow(0)
        every { snapshotVersion } returns MutableStateFlow(0)
        coEvery { getInProgressSnapshot(any()) } returns emptyList()
        coEvery { getNextUpSnapshot(any()) } returns emptyList()
        coEvery { getNoNextUpSeeds(any()) } returns emptyMap()
        coEvery { getPremiereEnrichments(any()) } returns emptyList()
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

    private fun sampleMovieProgress(contentId: String, name: String) = WatchProgress(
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
        lastWatched = 2_000L
    )

    private fun sampleFinishedEpisode(contentId: String, name: String) = WatchProgress(
        contentId = contentId,
        contentType = "series",
        name = name,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:1:1",
        season = 1,
        episode = 1,
        episodeTitle = "Ep 1",
        position = 120_000L,
        duration = 120_000L,
        lastWatched = 1_000L,
        progressPercent = 100f
    )

    private fun sampleMeta(id: String, name: String, videos: List<CwVideoSummary> = emptyList()) = CwMetaSummary(
        id = id,
        name = name,
        poster = null,
        backdropUrl = null,
        logo = null,
        description = null,
        genres = emptyList(),
        releaseInfo = null,
        imdbRating = null,
        language = null,
        country = null,
        videos = videos
    )

    private fun sampleNextUpInfo(contentId: String, name: String) = NextUpInfo(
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
        thumbnail = null,
        lastWatched = 1_000L,
        sortTimestamp = 1_000L,
        seedSeason = 1,
        seedEpisode = 1
    )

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

    /** In-memory stores, so no DataStore write can outlive the test and touch a deleted directory. */
    private fun inMemoryStoreFactory(): ProfileDataStoreFactory {
        val stores = ConcurrentHashMap<Pair<Int, String>, TestPreferencesStore>()
        return mockk {
            every { get(any(), any()) } answers {
                stores.computeIfAbsent(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() }
            }
        }
    }

    private fun newViewModel(
        profileManager: ProfileManager,
        cwEnrichmentCache: ContinueWatchingEnrichmentCache = mockk(relaxed = true) {
            every { cacheCleared } returns MutableStateFlow(0)
        },
        episodeShuffleStore: EpisodeShuffleStore = mockk(relaxed = true) {
            every { profiles } returns MutableStateFlow(EpisodeShuffleProfile(profileId = 1, available = false))
        },
        watchProgressRepository: WatchProgressRepository = defaultWatchProgressRepository(),
        dismissedNextUpKeys: Flow<Set<String>> = MutableStateFlow(emptySet()),
        watchProgressSource: MutableStateFlow<WatchProgressSource> = MutableStateFlow(WatchProgressSource.NUVIO_SYNC),
        watchedSeriesProfileManager: ProfileManager = profileManager
    ): HomeViewModel {
        val watchedSeriesHolder = WatchedSeriesStateHolder(inMemoryStoreFactory(), watchedSeriesProfileManager)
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
            every { this@mockk.watchProgressSource } returns watchProgressSource
            every { continueWatchingDaysCap } returns MutableStateFlow(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            every { this@mockk.dismissedNextUpKeys } returns dismissedNextUpKeys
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
