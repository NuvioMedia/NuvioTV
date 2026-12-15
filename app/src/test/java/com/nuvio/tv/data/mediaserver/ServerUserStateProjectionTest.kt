package com.nuvio.tv.data.mediaserver

import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class ServerUserStateProjectionTest {
    private val server = fakeServerRepository()
    private val connection = server.second
    private val progressRepository = mockk<WatchProgressRepository>(relaxed = true)
    private val progressPreferences = mockk<WatchProgressPreferences>()
    private val watchedPreferences = mockk<WatchedItemsPreferences>(relaxed = true)
    private val projection = ServerUserStateProjection(
        catalog = mockk(relaxed = true),
        repository = server.first,
        watchProgressRepository = progressRepository,
        watchProgressPreferences = progressPreferences,
        watchedItemsPreferences = watchedPreferences,
        profileManager = mockk {
            every { isProfileDeleted(any()) } returns false
            every { activeProfileId } returns MutableStateFlow(1)
            every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
            coEvery { currentPersistedActiveProfileId() } returns 1
        }
    )

    private val seriesId = ServerItemRef(connection.id, FakeServerProvider.SHOW_ID).encode()

    private fun state(episode: Int, played: Boolean, positionMs: Long = 0L, lastPlayed: Long? = 1_000L) = ServerUserState(
        videoId = ServerItemRef(connection.id, "ep$episode").encode(),
        positionMs = positionMs,
        durationMs = 60_000L,
        played = played,
        lastPlayedEpochMs = lastPlayed,
        season = 1,
        episode = episode,
        title = "Episode $episode"
    )

    @Test
    fun importsNothingUntilEnabled() = runBlocking {
        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )

        projection.apply(details)

        coVerify(exactly = 0) { watchedPreferences.markAsWatchedBatch(any(), any()) }
        coVerify(exactly = 0) { progressRepository.saveProgressBatch(any(), any(), any()) }
    }

    @Test
    fun mirrorsServerStateIntoLocalHistory() = runBlocking {
        server.first.setImportWatchState(connection.id, true)
        every { watchedPreferences.getWatchedEpisodesForContent(seriesId, 1) } returns flowOf(setOf(1 to 2, 1 to 3))
        every { progressPreferences.getEpisodeProgress(seriesId, 1, 4, 1) } returns flowOf(null)
        every { progressPreferences.getEpisodeProgress(seriesId, 1, 5, 1) } returns flowOf(
            WatchProgress(seriesId, "series", "Show", null, null, null, "v", 1, 5, null, 1L, 2L, lastWatched = 9_000L)
        )
        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(
                state(1, played = true),
                state(2, played = true),
                state(3, played = false),
                state(4, played = false, positionMs = 30_000L),
                state(5, played = false, positionMs = 10_000L),
                state(6, played = false, positionMs = 10_000L, lastPlayed = null)
            )
        )

        projection.apply(details)

        val marked = slot<List<WatchedItem>>()
        coVerify { watchedPreferences.markAsWatchedBatch(capture(marked), 1) }
        assertEquals(listOf(1 to 1), marked.captured.map { it.season to it.episode })
        coVerify { watchedPreferences.unmarkAsWatchedBatch(seriesId, listOf(1 to 3), 1) }

        val saved = slot<List<WatchProgress>>()
        coVerify { progressRepository.saveProgressBatch(capture(saved), false, 1) }
        assertEquals(listOf(4), saved.captured.map { it.episode })
        assertEquals(30_000L, saved.captured.single().position)
        assertEquals(ServerCatalog.baseUrl(connection.id), saved.captured.single().addonBaseUrl)
    }

    @Test
    fun detailsForAProfileDeletedWhileItsLastProgressIsReadWriteNothingToIt() = runBlocking {
        val deleted = AtomicBoolean(false)
        val watchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true) { every { getWatchedEpisodesForContent(seriesId, 2) } returns flowOf(setOf(1 to 3)) }
        val progressPrefs = mockk<WatchProgressPreferences>(relaxed = true) {
            every { getEpisodeProgress(seriesId, 1, 2, 2) } returns flow { deleted.set(true); emit(null) }
        }
        val progressRepo = mockk<WatchProgressRepository>(relaxed = true)
        val localProjection = projection(repositoryOnProfile(2), progressRepo, progressPrefs, watchedPrefs, profileId = 2, deleted = { it == 2 && deleted.get() })

        localProjection.apply(ServerDetailsLoadedEvent(2, seriesDetails(state(1, true), state(2, false, 30_000L), state(3, false))))

        verifyNoWrites(progressRepo, watchedPrefs)
    }

    @Test
    fun detailsForAProfileDeletedWhileTheyApplyReadAndWriteNothingMoreOfIt() = runBlocking {
        val deleted = AtomicBoolean(false)
        val watchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true) { every { getWatchedEpisodesForContent(seriesId, 2) } returns flowOf(setOf(1 to 3)) }
        val progressPrefs = mockk<WatchProgressPreferences>(relaxed = true) {
            every { getEpisodeProgress(seriesId, 1, 2, 2) } returns flow { deleted.set(true); emit(null) }
            every { getEpisodeProgress(seriesId, 1, 4, 2) } returns flowOf(null)
        }
        val progressRepo = mockk<WatchProgressRepository>(relaxed = true)
        val localProjection = projection(repositoryOnProfile(2), progressRepo, progressPrefs, watchedPrefs, profileId = 2, deleted = { it == 2 && deleted.get() })
        val details = seriesDetails(state(1, true), state(2, false, 30_000L), state(3, false), state(4, false, 20_000L))

        localProjection.apply(ServerDetailsLoadedEvent(2, details))

        verify(exactly = 1) { progressPrefs.getEpisodeProgress(any(), any(), any(), any()) }
        verify(exactly = 0) { watchedPrefs.getWatchedEpisodesForContent(any(), any()) }
        verify(exactly = 0) { watchedPrefs.observeAllItems(any()) }
        verifyNoWrites(progressRepo, watchedPrefs)

        // Already deleted before the details arrive: nothing is read.
        localProjection.apply(ServerDetailsLoadedEvent(2, details))
        verify(exactly = 1) { progressPrefs.getEpisodeProgress(any(), any(), any(), any()) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aStoreCancelledUnderAnApplyDropsThatEventAndKeepsApplyingLaterOnes() = runTest {
        server.first.setImportWatchState(connection.id, true)
        every { watchedPreferences.getWatchedEpisodesForContent(seriesId, 1) } returnsMany listOf(
            flow { throw CancellationException("store scope cancelled") },
            flowOf(emptySet())
        )
        val events = Channel<ServerDetailsLoadedEvent>(Channel.UNLIMITED)
        val collecting = projection(
            server.first, progressRepository, progressPreferences, watchedPreferences,
            catalog = mockk(relaxed = true) { every { detailsLoaded } returns events.receiveAsFlow() },
            dispatcher = StandardTestDispatcher(testScheduler)
        )
        val event = ServerDetailsLoadedEvent(1, seriesDetails(state(1, true)))

        collecting.start()
        events.trySend(event)
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 0) { watchedPreferences.markAsWatchedBatch(any(), any()) }

        events.trySend(event)
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 1) { watchedPreferences.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
    }

    @Test
    fun ignoresItemsFromUnknownConnections() = runBlocking {
        val details = ServerItemDetails(
            meta = meta(ServerItemRef("missing", "1").encode(), ServerMediaKind.MOVIE, "Film"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true))
        )

        projection.apply(details)

        coVerify(exactly = 0) { watchedPreferences.markAsWatchedBatch(any(), any()) }
        coVerify(exactly = 0) { progressRepository.saveProgressBatch(any(), any(), any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun startSubscribesEagerlyBeforeEarlyDetailsLoadedEmission() = kotlinx.coroutines.test.runTest {
        server.first.setImportWatchState(connection.id, true)
        every { watchedPreferences.getWatchedEpisodesForContent(seriesId, 1) } returns flowOf(emptySet())
        every { progressPreferences.getEpisodeProgress(seriesId, 1, 2, 1) } returns flowOf(null)

        val detailsFlow = kotlinx.coroutines.flow.MutableSharedFlow<ServerDetailsLoadedEvent>(extraBufferCapacity = 16)
        val catalog = mockk<ServerCatalog>(relaxed = true) {
            every { detailsLoaded } returns detailsFlow
        }
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val eagerProjection = ServerUserStateProjection(
            catalog = catalog,
            repository = server.first,
            watchProgressRepository = progressRepository,
            watchProgressPreferences = progressPreferences,
            watchedItemsPreferences = watchedPreferences,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns MutableStateFlow(1)
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } returns 1
            },
            dispatcher = dispatcher
        )

        eagerProjection.start()
        eagerProjection.start()
        // Before runCurrent(), undispatched start must already have attached the collector.
        assertEquals(1, detailsFlow.subscriptionCount.value)

        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )
        org.junit.Assert.assertTrue(detailsFlow.tryEmit(ServerDetailsLoadedEvent(profileId = 1, details = details)))

        testScheduler.runCurrent()

        coVerify(exactly = 1) { watchedPreferences.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
        coVerify(exactly = 1) { progressRepository.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun serverCatalogBuffersDetailsEmittedBeforeProjectionStarts() = kotlinx.coroutines.test.runTest {
        val provider = FakeServerProvider().apply {
            userStates[FakeServerProvider.SHOW_ID] = listOf(
                state(1, played = true),
                state(2, played = false, positionMs = 30_000L)
            )
        }
        val (repo, conn) = fakeServerRepository(provider)
        repo.setImportWatchState(conn.id, true)
        val showRef = ServerItemRef(conn.id, FakeServerProvider.SHOW_ID)
        val showId = showRef.encode()
        val activeProfile = MutableStateFlow(1)
        val resolvedProfile = MutableStateFlow<Int?>(1)

        val localWatchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true)
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>(relaxed = true)
        every { localWatchedPrefs.getWatchedEpisodesForContent(showId, 1) } returns flowOf(emptySet())
        every { localProgressPrefs.getEpisodeProgress(showId, 1, 2, 1) } returns flowOf(null)

        val realCatalog = ServerCatalog(
            context = mockk(relaxed = true),
            repository = repo,
            addonRepository = mockk(relaxed = true)
        )
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val bufferedProjection = ServerUserStateProjection(
            catalog = realCatalog,
            repository = repo,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns resolvedProfile
                coEvery { currentPersistedActiveProfileId() } answers { activeProfile.value }
            },
            dispatcher = dispatcher
        )

        // Load details BEFORE projection.start() is called — channel must buffer the event.
        realCatalog.details(showRef)

        bufferedProjection.start()
        testScheduler.runCurrent()

        coVerify(exactly = 1) { localWatchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun bufferedDetailsFromPreviousProfileAreDroppedAfterProfileSwitch() = kotlinx.coroutines.test.runTest {
        val provider = FakeServerProvider().apply {
            userStates[FakeServerProvider.SHOW_ID] = listOf(
                state(1, played = true),
                state(2, played = false, positionMs = 30_000L)
            )
        }
        val (repo, conn) = fakeServerRepository(provider)
        repo.setImportWatchState(conn.id, true)
        val showRef = ServerItemRef(conn.id, FakeServerProvider.SHOW_ID)
        val showId = showRef.encode()
        val activeProfile = MutableStateFlow(1)
        val resolvedProfile = MutableStateFlow<Int?>(1)

        // Strict (non-relaxed) mocks with valid reads for BOTH profiles so reverting the guard
        // actually performs writes and fails the assertions instead of throwing on empty Flow.first().
        val localWatchedPrefs = mockk<WatchedItemsPreferences>()
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>()
        for (pid in listOf(1, 2)) {
            every { localWatchedPrefs.getWatchedEpisodesForContent(showId, pid) } returns flowOf(emptySet())
            every { localProgressPrefs.getEpisodeProgress(showId, 1, 2, pid) } returns flowOf(null)
            coJustRun { localWatchedPrefs.markAsWatchedBatch(any(), pid) }
            coJustRun { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), pid) }
        }
        coJustRun { localProgressRepo.saveProgressBatch(any(), any(), any()) }

        val realCatalog = ServerCatalog(
            context = mockk(relaxed = true),
            repository = repo,
            addonRepository = mockk(relaxed = true)
        )
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val bufferedProjection = ServerUserStateProjection(
            catalog = realCatalog,
            repository = repo,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns resolvedProfile
                coEvery { currentPersistedActiveProfileId() } answers { activeProfile.value }
            },
            dispatcher = dispatcher
        )

        // Buffer details under profile 1, then switch to profile 2 before projection starts.
        realCatalog.details(showRef)
        activeProfile.value = 2
        resolvedProfile.value = 2

        bufferedProjection.start()
        testScheduler.runCurrent()

        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), any()) }
        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun eventFromThePreviousProfileIsDroppedWhileTheActiveProfileStillLags() = kotlinx.coroutines.test.runTest {
        server.first.setImportWatchState(connection.id, true)

        // Profile 2 is already persisted, the in-memory active profile still lags at 1, and the event was
        // loaded under profile 1. Only the persisted profile decides: the event's profile is stale, so it is dropped.
        val localWatchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true)
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>(relaxed = true)
        every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, 1) } returns flowOf(emptySet())
        every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, 1) } returns flowOf(null)

        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = server.first,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns MutableStateFlow(1)
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } returns 2
            }
        )
        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )

        localProjection.apply(ServerDetailsLoadedEvent(profileId = 1, details = details))

        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), any()) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), any()) }
        coVerify(exactly = 0) { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun coldStartTagsWithServerRepositoryProfileAndWaitsForActiveProfileReady() = kotlinx.coroutines.test.runTest {
        val provider = FakeServerProvider().apply {
            userStates[FakeServerProvider.SHOW_ID] = listOf(
                state(1, played = true),
                state(2, played = false, positionMs = 30_000L)
            )
        }
        val persistence = MemoryServerPersistence()
        val seedRepo = ServerRepository(
            persistence = persistence,
            providers = listOf(provider),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            initialProfileId = 2
        )
        val conn = ServerConnection(
            id = "cp2",
            providerId = provider.id,
            name = "Box P2",
            address = "https://fake.example",
            remoteServerId = "server-2",
            remoteUserId = "user-2",
            userName = "viewer",
            credentialRef = "kcp2",
            libraries = listOf(FakeServerProvider.MOVIE_LIBRARY, FakeServerProvider.SERIES_LIBRARY),
            importWatchState = true
        )
        seedRepo.store(conn, token = "token")
        // Cold-start repository whose loadedProfileId is initially null; verifies callWithProfile
        // calls ensureLoaded() before capturing startedGeneration (no self-cancel on first call).
        val repo = ServerRepository(
            persistence = persistence,
            providers = listOf(provider),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            initialProfileId = 2
        )
        val showRef = ServerItemRef(conn.id, FakeServerProvider.SHOW_ID)
        val showId = showRef.encode()

        // Simulate ProfileManager where activeProfileReady flips to true BEFORE activeProfileId updates
        // from default 1 to persisted 2; resolvedActiveProfileId stays null until the restored id arrives.
        val activeProfile = MutableStateFlow(1)
        val activeProfileReady = MutableStateFlow(false)
        val resolvedProfile = MutableStateFlow<Int?>(null)

        val localWatchedPrefs = mockk<WatchedItemsPreferences>()
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>()
        every { localWatchedPrefs.getWatchedEpisodesForContent(showId, 2) } returns flowOf(emptySet())
        every { localProgressPrefs.getEpisodeProgress(showId, 1, 2, 2) } returns flowOf(null)
        coJustRun { localProgressRepo.saveProgressBatch(any(), any(), any()) }
        coJustRun { localWatchedPrefs.markAsWatchedBatch(any(), 2) }
        coJustRun { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), 2) }

        val realCatalog = ServerCatalog(
            context = mockk(relaxed = true),
            repository = repo,
            addonRepository = mockk(relaxed = true)
        )
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val coldStartProjection = ServerUserStateProjection(
            catalog = realCatalog,
            repository = repo,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns activeProfile
                every { this@mockk.activeProfileReady } returns activeProfileReady
                every { resolvedActiveProfileId } returns resolvedProfile
                coEvery { currentPersistedActiveProfileId() } answers { activeProfile.value }
            },
            dispatcher = dispatcher
        )

        coldStartProjection.start()
        realCatalog.details(showRef)
        // Flip activeProfileReady BEFORE activeProfileId/resolvedActiveProfileId updates.
        activeProfileReady.value = true
        testScheduler.runCurrent()

        // Must NOT drop or apply under default profile 1 before resolvedActiveProfileId emits 2.
        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), any()) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), any()) }

        // Authoritative resolved profile id arrives -> buffered event applies to profile 2.
        activeProfile.value = 2
        resolvedProfile.value = 2
        testScheduler.runCurrent()

        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 2) }
        coVerify(exactly = 1) { localWatchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 2) }
        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), 1) }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun eventImmediatelyAfterProfileSwitchWritesToEventProfileWhenActiveProfileStateFlowLags() = runTest {
        val (progressRepo, progressPrefs, watchedPrefs) = strictStoreMocks()
        val localProjection = projection(repositoryOnProfile(2), progressRepo, progressPrefs, watchedPrefs, profileId = 1, persisted = { 2 })

        localProjection.apply(ServerDetailsLoadedEvent(2, seriesDetails(state(1, true), state(2, false, 30_000L))))

        coVerify(exactly = 1) { progressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 2) }
        coVerify(exactly = 1) { watchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 2) }
        verifyNoWrites(progressRepo, watchedPrefs, profileId = 1)
    }

    @Test
    fun eventIsDroppedWhileTheRepositoryHasAnotherProfilesConnectionsLoaded() = runBlocking {
        val watchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true) { every { getWatchedEpisodesForContent(seriesId, 1) } returns flowOf(emptySet()) }
        val progressPrefs = mockk<WatchProgressPreferences> { every { getEpisodeProgress(seriesId, 1, 2, 1) } returns flowOf(null) }
        val progressRepo = mockk<WatchProgressRepository>(relaxed = true)

        projection(repositoryOnProfile(2), progressRepo, progressPrefs, watchedPrefs)
            .apply(ServerDetailsLoadedEvent(1, seriesDetails(state(1, true), state(2, false, 30_000L))))

        verifyNoWrites(progressRepo, watchedPrefs)
    }

    private fun seriesDetails(vararg states: ServerUserState) =
        ServerItemDetails(meta(seriesId, ServerMediaKind.SERIES, "Show"), TrackingExternalIds(), states.toList())

    private fun strictStoreMocks(): Triple<WatchProgressRepository, WatchProgressPreferences, WatchedItemsPreferences> {
        val watchedPrefs = mockk<WatchedItemsPreferences>()
        val progressPrefs = mockk<WatchProgressPreferences>()
        val progressRepo = mockk<WatchProgressRepository>()
        for (pid in listOf(1, 2)) {
            every { progressPrefs.getEpisodeProgress(seriesId, 1, 2, pid) } returns flowOf(null)
            every { watchedPrefs.getWatchedEpisodesForContent(seriesId, pid) } returns flowOf(emptySet())
            coJustRun { watchedPrefs.markAsWatchedBatch(any(), pid) }
            coJustRun { watchedPrefs.unmarkAsWatchedBatch(any(), any(), pid) }
        }
        coJustRun { progressRepo.saveProgressBatch(any(), any(), any()) }
        return Triple(progressRepo, progressPrefs, watchedPrefs)
    }

    private fun verifyNoWrites(progressRepo: WatchProgressRepository, watchedPrefs: WatchedItemsPreferences, profileId: Int? = null) {
        if (profileId == null) {
            coVerify(exactly = 0) { progressRepo.saveProgressBatch(any(), any(), any()) }
            coVerify(exactly = 0) { watchedPrefs.markAsWatchedBatch(any(), any()) }
            coVerify(exactly = 0) { watchedPrefs.unmarkAsWatchedBatch(any(), any(), any()) }
        } else {
            coVerify(exactly = 0) { progressRepo.saveProgressBatch(any(), any(), profileId) }
            coVerify(exactly = 0) { watchedPrefs.markAsWatchedBatch(any(), profileId) }
            coVerify(exactly = 0) { watchedPrefs.unmarkAsWatchedBatch(any(), any(), profileId) }
        }
    }

    private fun projection(
        repository: ServerRepository,
        progressRepository: WatchProgressRepository,
        progressPreferences: WatchProgressPreferences,
        watchedPreferences: WatchedItemsPreferences,
        profileId: Int = 1,
        active: StateFlow<Int> = MutableStateFlow(profileId),
        persisted: () -> Int = { active.value },
        deleted: (Int) -> Boolean = { false },
        catalog: ServerCatalog = mockk(relaxed = true),
        dispatcher: CoroutineDispatcher = Dispatchers.IO
    ) = ServerUserStateProjection(
        catalog, repository, progressRepository, progressPreferences, watchedPreferences,
        mockk {
            every { isProfileDeleted(any()) } answers { deleted(firstArg()) }
            every { activeProfileId } returns active
            every { activeProfileReady } returns MutableStateFlow(true)
            every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(profileId)
            coEvery { currentPersistedActiveProfileId() } answers { persisted() }
        },
        dispatcher
    )

    private fun repositoryOnProfile(profileId: Int) =
        ServerRepository(MemoryServerPersistence(), listOf(FakeServerProvider()), CoroutineScope(Dispatchers.Unconfined), initialProfileId = profileId)
            .apply { store(connection, token = "token"); setImportWatchState(connection.id, true) }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aProfileSwitchMidApplyStillWritesEverythingToTheEventProfileAndNothingToTheNewOne() = runTest {
        server.first.setImportWatchState(connection.id, true)
        for (switchDuringWatchedRead in listOf(false, true)) {
            val activeProfile = MutableStateFlow(1)
            val readGate = CompletableDeferred<Unit>()
            val (progressRepo, progressPrefs, watchedPrefs) = strictStoreMocks()
            if (switchDuringWatchedRead) {
                every { watchedPrefs.getWatchedEpisodesForContent(seriesId, 1) } returns flow { readGate.await(); emit(emptySet()) }
            } else {
                every { progressPrefs.getEpisodeProgress(seriesId, 1, 2, 1) } returns flow { readGate.await(); emit(null) }
            }
            val localProjection = projection(server.first, progressRepo, progressPrefs, watchedPrefs, active = activeProfile)

            val applying = async { localProjection.apply(ServerDetailsLoadedEvent(1, seriesDetails(state(1, true), state(2, false, 30_000L)))) }
            testScheduler.runCurrent()
            if (switchDuringWatchedRead) {
                coVerify(exactly = 1) { progressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }
            }
            activeProfile.value = 2
            readGate.complete(Unit)
            applying.await()

            coVerify(exactly = 1) { progressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }
            coVerify(exactly = 1) { watchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
            coVerify(exactly = 1) { watchedPrefs.unmarkAsWatchedBatch(seriesId, emptyList(), 1) }
            verifyNoWrites(progressRepo, watchedPrefs, profileId = 2)
        }
    }
}
