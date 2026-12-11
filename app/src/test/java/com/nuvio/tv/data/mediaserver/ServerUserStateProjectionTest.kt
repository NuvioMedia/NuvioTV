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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun detailsForAProfileDeletedWhileTheyApplyWriteNothingToIt() = runBlocking {
        val provider = FakeServerProvider()
        val repository = ServerRepository(
            persistence = MemoryServerPersistence(),
            providers = listOf(provider),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            initialProfileId = 2
        )
        val profile2Connection = ServerConnection(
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
        repository.store(profile2Connection, token = "token")
        val showId = ServerItemRef(profile2Connection.id, FakeServerProvider.SHOW_ID).encode()
        val profile2Deleted = java.util.concurrent.atomic.AtomicBoolean(false)
        val localWatchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true)
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>(relaxed = true)
        every { localWatchedPrefs.getWatchedEpisodesForContent(showId, 2) } returns flowOf(setOf(1 to 3))
        // Profile 2 is deleted while its stored progress is read.
        every { localProgressPrefs.getEpisodeProgress(showId, 1, 2, 2) } returns flow {
            profile2Deleted.set(true)
            emit(null)
        }
        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = repository,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } answers { firstArg<Int>() == 2 && profile2Deleted.get() }
                every { activeProfileId } returns MutableStateFlow(2)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(2)
                coEvery { currentPersistedActiveProfileId() } returns 2
            }
        )
        val details = ServerItemDetails(
            meta = meta(showId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(
                state(1, played = true),
                state(2, played = false, positionMs = 30_000L),
                state(3, played = false)
            )
        )

        localProjection.apply(ServerDetailsLoadedEvent(profileId = 2, details = details))

        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), any()) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), any()) }
        coVerify(exactly = 0) { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), any()) }
    }

    @Test
    fun detailsForAProfileDeletedWhileTheyApplyReadNothingMoreFromIt() = runBlocking {
        val provider = FakeServerProvider()
        val repository = ServerRepository(
            persistence = MemoryServerPersistence(),
            providers = listOf(provider),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            initialProfileId = 2
        )
        val profile2Connection = ServerConnection(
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
        repository.store(profile2Connection, token = "token")
        val showId = ServerItemRef(profile2Connection.id, FakeServerProvider.SHOW_ID).encode()
        val profile2Deleted = java.util.concurrent.atomic.AtomicBoolean(false)
        val localWatchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true)
        val localProgressPrefs = mockk<WatchProgressPreferences>(relaxed = true)
        // Profile 2 is deleted while the first stored progress is read. Opening its stores again, even to
        // read, would recreate them.
        every { localProgressPrefs.getEpisodeProgress(showId, 1, 2, 2) } returns flow {
            profile2Deleted.set(true)
            emit(null)
        }
        every { localProgressPrefs.getEpisodeProgress(showId, 1, 4, 2) } returns flowOf(null)
        every { localWatchedPrefs.getWatchedEpisodesForContent(showId, 2) } returns flowOf(emptySet())
        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = repository,
            watchProgressRepository = mockk(relaxed = true),
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } answers { firstArg<Int>() == 2 && profile2Deleted.get() }
                every { activeProfileId } returns MutableStateFlow(2)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(2)
                coEvery { currentPersistedActiveProfileId() } returns 2
            }
        )
        val details = ServerItemDetails(
            meta = meta(showId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(
                state(1, played = true),
                state(2, played = false, positionMs = 30_000L),
                state(4, played = false, positionMs = 20_000L)
            )
        )

        localProjection.apply(ServerDetailsLoadedEvent(profileId = 2, details = details))

        io.mockk.verify(exactly = 1) { localProgressPrefs.getEpisodeProgress(any(), any(), any(), any()) }
        io.mockk.verify(exactly = 0) { localWatchedPrefs.getWatchedEpisodesForContent(any(), any()) }
        io.mockk.verify(exactly = 0) { localWatchedPrefs.observeAllItems(any()) }

        // Deleted before the details arrive: nothing of it is read.
        localProjection.apply(ServerDetailsLoadedEvent(profileId = 2, details = details))
        io.mockk.verify(exactly = 1) { localProgressPrefs.getEpisodeProgress(any(), any(), any(), any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun aStoreCancelledUnderAnApplyDropsThatEventAndKeepsApplyingLaterOnes() = kotlinx.coroutines.test.runTest {
        server.first.setImportWatchState(connection.id, true)
        // The first read throws as a DataStore of a profile deleted mid-apply does (its scope was cancelled).
        every { watchedPreferences.getWatchedEpisodesForContent(seriesId, 1) } returnsMany listOf(
            flow { throw kotlinx.coroutines.CancellationException("store scope cancelled") },
            flowOf(emptySet())
        )
        val events = kotlinx.coroutines.channels.Channel<ServerDetailsLoadedEvent>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val collectingProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true) {
                every { detailsLoaded } returns events.receiveAsFlow()
            },
            repository = server.first,
            watchProgressRepository = progressRepository,
            watchProgressPreferences = progressPreferences,
            watchedItemsPreferences = watchedPreferences,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns MutableStateFlow(1)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } returns 1
            },
            dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        )
        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true))
        )

        collectingProjection.start()
        events.trySend(ServerDetailsLoadedEvent(profileId = 1, details = details))
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 0) { watchedPreferences.markAsWatchedBatch(any(), any()) }

        events.trySend(ServerDetailsLoadedEvent(profileId = 1, details = details))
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

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun eventImmediatelyAfterProfileSwitchWritesToEventProfileWhenActiveProfileStateFlowLags() = kotlinx.coroutines.test.runTest {
        // StateFlows STILL lag at profile 1 right after setActiveProfile(2), while DataStore already persists 2.
        // The server repository has profile 2's connections loaded, as it has when it tagged the event
        // with profile 2. Every read and write must target profile 2, never the lagging activeProfileId=1.
        val laggingActiveProfile = MutableStateFlow(1)
        val laggingResolvedProfile = MutableStateFlow<Int?>(1)

        val localWatchedPrefs = mockk<WatchedItemsPreferences>()
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>()
        for (pid in listOf(1, 2)) {
            every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, pid) } returns flowOf(emptySet())
            every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, pid) } returns flowOf(null)
            coJustRun { localWatchedPrefs.markAsWatchedBatch(any(), pid) }
            coJustRun { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), pid) }
        }
        coJustRun { localProgressRepo.saveProgressBatch(any(), any(), any()) }

        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = repositoryOnProfile(2),
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns laggingActiveProfile
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns laggingResolvedProfile
                coEvery { currentPersistedActiveProfileId() } returns 2
            }
        )

        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )

        localProjection.apply(ServerDetailsLoadedEvent(profileId = 2, details = details))

        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 2) }
        coVerify(exactly = 1) { localWatchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 2) }
        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), 1) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), 1) }
        coVerify(exactly = 0) { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), 1) }
    }

    @Test
    fun eventIsDroppedWhileTheRepositoryHasAnotherProfilesConnectionsLoaded() = runBlocking {
        // Profile 1 is active and persisted again, but the server repository still has profile 2's
        // connections loaded. Profile 2's connection has the same id and imports watch state; that
        // says nothing about profile 1's, so profile 1's details must not be mirrored with it.
        val localWatchedPrefs = mockk<WatchedItemsPreferences>(relaxed = true)
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>(relaxed = true)
        every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, 1) } returns flowOf(emptySet())
        every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, 1) } returns flowOf(null)
        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = repositoryOnProfile(2),
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns MutableStateFlow(1)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } returns 1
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

    /** A repository with [profileId]'s connections loaded, holding [connection] with watch-state import on. */
    private fun repositoryOnProfile(profileId: Int): ServerRepository =
        ServerRepository(
            persistence = MemoryServerPersistence(),
            providers = listOf(FakeServerProvider()),
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
            initialProfileId = profileId
        ).apply {
            store(connection, token = "token")
            setImportWatchState(connection.id, true)
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun midIsNewerProfileSwitchWritesExplicitlyToEventProfileAndNeverToNewProfile() = kotlinx.coroutines.test.runTest {
        server.first.setImportWatchState(connection.id, true)
        val activeProfile = MutableStateFlow(1)
        val isNewerGate = CompletableDeferred<WatchProgress?>()

        val localWatchedPrefs = mockk<WatchedItemsPreferences>()
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>()
        every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, 1) } returns flow { emit(isNewerGate.await()) }
        every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, 2) } returns flowOf(null)
        for (pid in listOf(1, 2)) {
            every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, pid) } returns flowOf(emptySet())
            coJustRun { localWatchedPrefs.markAsWatchedBatch(any(), pid) }
            coJustRun { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), pid) }
        }
        coJustRun { localProgressRepo.saveProgressBatch(any(), any(), any()) }

        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = server.first,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } answers { activeProfile.value }
            }
        )

        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )
        val applyDeferred = async {
            localProjection.apply(ServerDetailsLoadedEvent(profileId = 1, details = details))
        }
        testScheduler.runCurrent()

        // Switch to profile 2 while apply() is suspended inside isNewer() for profile 1.
        activeProfile.value = 2
        isNewerGate.complete(null)
        applyDeferred.await()

        // Writes go strictly to the event's profile 1 and never touch the newly active profile 2.
        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }
        coVerify(exactly = 1) { localWatchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
        coVerify(exactly = 0) { localProgressRepo.saveProgressBatch(any(), any(), 2) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), 2) }
        coVerify(exactly = 0) { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), 2) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun profileSwitchDuringWatchedStateReadStillWritesWatchedStateToEventProfile() = kotlinx.coroutines.test.runTest {
        server.first.setImportWatchState(connection.id, true)
        val activeProfile = MutableStateFlow(1)
        val watchedReadGate = CompletableDeferred<Set<Pair<Int, Int>>>()

        val localWatchedPrefs = mockk<WatchedItemsPreferences>()
        val localProgressPrefs = mockk<WatchProgressPreferences>()
        val localProgressRepo = mockk<WatchProgressRepository>()
        every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, 1) } returns flow { emit(watchedReadGate.await()) }
        every { localWatchedPrefs.getWatchedEpisodesForContent(seriesId, 2) } returns flowOf(emptySet())
        for (pid in listOf(1, 2)) {
            every { localProgressPrefs.getEpisodeProgress(seriesId, 1, 2, pid) } returns flowOf(null)
            coJustRun { localWatchedPrefs.markAsWatchedBatch(any(), pid) }
            coJustRun { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), pid) }
        }
        coJustRun { localProgressRepo.saveProgressBatch(any(), any(), any()) }

        val localProjection = ServerUserStateProjection(
            catalog = mockk(relaxed = true),
            repository = server.first,
            watchProgressRepository = localProgressRepo,
            watchProgressPreferences = localProgressPrefs,
            watchedItemsPreferences = localWatchedPrefs,
            profileManager = mockk {
                every { isProfileDeleted(any()) } returns false
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
                every { resolvedActiveProfileId } returns MutableStateFlow<Int?>(1)
                coEvery { currentPersistedActiveProfileId() } answers { activeProfile.value }
            }
        )

        val details = ServerItemDetails(
            meta = meta(seriesId, ServerMediaKind.SERIES, "Show"),
            externalIds = TrackingExternalIds(),
            userStates = listOf(state(1, played = true), state(2, played = false, positionMs = 30_000L))
        )
        val applyDeferred = async {
            localProjection.apply(ServerDetailsLoadedEvent(profileId = 1, details = details))
        }
        testScheduler.runCurrent()

        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(match { it.single().episode == 2 }, false, 1) }

        // Switch to profile 2 while apply() is suspended reading profile 1's watched episodes.
        activeProfile.value = 2
        watchedReadGate.complete(emptySet())
        applyDeferred.await()

        coVerify(exactly = 1) { localProgressRepo.saveProgressBatch(any(), any(), any()) }
        coVerify(exactly = 1) { localWatchedPrefs.markAsWatchedBatch(match { it.single().episode == 1 }, 1) }
        coVerify(exactly = 1) { localWatchedPrefs.unmarkAsWatchedBatch(seriesId, emptyList(), 1) }
        coVerify(exactly = 0) { localWatchedPrefs.markAsWatchedBatch(any(), 2) }
        coVerify(exactly = 0) { localWatchedPrefs.unmarkAsWatchedBatch(any(), any(), 2) }
    }
}
