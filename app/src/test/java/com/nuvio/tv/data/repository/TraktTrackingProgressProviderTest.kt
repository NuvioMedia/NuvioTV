package com.nuvio.tv.data.repository

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.trakt.TraktSnapshotProjection
import com.nuvio.tv.data.trakt.TraktSyncRepository
import com.nuvio.tv.data.trakt.TraktSyncSnapshot
import com.nuvio.tv.data.trakt.TRAKT_SNAPSHOT_SCHEMA_VERSION
import com.nuvio.tv.data.trakt.episodePlayback
import com.nuvio.tv.data.trakt.traktShow
import com.nuvio.tv.data.trakt.watchedEpisode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class TraktTrackingProgressProviderTest {

    @Test
    fun `only paused episodes are mapped to the addon numbering`() = runBlocking<Unit> {
        val jujutsu = traktShow(
            imdb = "tt12343534",
            tmdb = 95479,
            trakt = 172169,
            title = "Jujutsu Kaisen",
            episodes = listOf(watchedEpisode(1, 24, "2026-12-01T20:00:00Z"))
        )
        val shows = (1..20).map { index ->
            traktShow(
                imdb = "tt90000$index",
                tmdb = 90000 + index,
                trakt = 90000 + index,
                title = "Show $index",
                episodes = listOf(watchedEpisode(1, 1, "2026-11-${(index % 28 + 1).toString().padStart(2, '0')}T20:00:00Z"))
            )
        }
        val snapshot = TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = shows + jujutsu,
            playback = listOf(episodePlayback(1, jujutsu, 1, 26, 40f, "2026-12-02T20:00:00Z"))
        )
        val requested = Collections.synchronizedList(mutableListOf<Triple<String, Int, Int>>())
        val provider = provider(snapshot, requested, MemoryMappingStorage())

        val emitted = provider.allProgress.take(2).toList()

        assertEquals(listOf(Triple("tt12343534", 1, 26)), requested.toList())
        val paused = emitted.last().single { it.contentId == "tt12343534" && !it.isCompleted() }
        assertEquals(2 to 2, paused.season to paused.episode)
        assertEquals("kitsu:45857:2", paused.videoId)
        assertEquals(21, emitted.last().count { it.isCompleted() })
    }

    @Test
    fun `stored mappings are reused after a restart`() = runBlocking<Unit> {
        val snapshot = pausedJujutsuSnapshot()
        val storage = MemoryMappingStorage()
        val firstRequests = Collections.synchronizedList(mutableListOf<Triple<String, Int, Int>>())
        provider(snapshot, firstRequests, storage).allProgress.take(2).toList()
        withTimeout(5_000) { while (storage.payloads[1] == null) delay(50) }

        val secondRequests = Collections.synchronizedList(mutableListOf<Triple<String, Int, Int>>())
        val restarted = provider(snapshot, secondRequests, storage)
        val first = restarted.allProgress.first()
        val seed = restarted.prepareNextUpSeed(first.single { !it.isCompleted() }.copy(season = 1, episode = 26))

        assertEquals(listOf(Triple("tt12343534", 1, 26)), firstRequests.toList())
        assertTrue(secondRequests.isEmpty())
        val paused = first.single { !it.isCompleted() }
        assertEquals(2 to 2, paused.season to paused.episode)
        assertEquals("kitsu:45857:2", paused.videoId)
        assertEquals(2 to 2, seed.season to seed.episode)
    }

    @Test
    fun `old stored mappings are resolved again`() = runBlocking<Unit> {
        val snapshot = pausedJujutsuSnapshot()
        val storage = MemoryMappingStorage()
        val resolvedAtMs = System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000
        storage.payloads[1] = """{"version":1,"episodes":[{"contentId":"tt12343534","season":1,"episode":26,"resolvedAtMs":$resolvedAtMs,"addonSeason":9,"addonEpisode":9}]}"""
        val requests = Collections.synchronizedList(mutableListOf<Triple<String, Int, Int>>())

        val emitted = provider(snapshot, requests, storage).allProgress.take(2).toList()

        assertEquals(listOf(Triple("tt12343534", 1, 26)), requests.toList())
        val paused = emitted.last().single { !it.isCompleted() }
        assertEquals(2 to 2, paused.season to paused.episode)
    }

    private fun pausedJujutsuSnapshot(): TraktSyncSnapshot {
        val jujutsu = traktShow(
            imdb = "tt12343534",
            tmdb = 95479,
            trakt = 172169,
            title = "Jujutsu Kaisen",
            episodes = listOf(watchedEpisode(1, 24, "2026-12-01T20:00:00Z"))
        )
        return TraktSyncSnapshot(
            schemaVersion = TRAKT_SNAPSHOT_SCHEMA_VERSION,
            isInitialized = true,
            watchedShows = listOf(jujutsu),
            playback = listOf(episodePlayback(1, jujutsu, 1, 26, 40f, "2026-12-02T20:00:00Z"))
        )
    }

    private fun provider(
        snapshot: TraktSyncSnapshot,
        requested: MutableList<Triple<String, Int, Int>>,
        storage: TraktEpisodeMappingStorage
    ): TraktTrackingProgressProvider {
        val mapping = mockk<TraktEpisodeMappingService> {
            coEvery { resolveAddonEpisode(any(), any(), any(), any(), any()) } coAnswers {
                requested += Triple(arg(0), arg(2), arg(3))
                AddonEpisodeResolution.Mapped(EpisodeMappingEntry(season = 2, episode = 2, videoId = "kitsu:45857:2"))
            }
        }
        val sync = mockk<TraktSyncRepository>(relaxed = true) {
            every { projection } returns MutableStateFlow(TraktSnapshotProjection.create(snapshot))
        }
        return TraktTrackingProgressProvider(
            syncRepository = sync,
            historyService = mockk(relaxed = true),
            episodeMappingService = mapping,
            layoutPreferences = mockk<LayoutPreferenceDataStore> {
                every { nextUpFromFurthestEpisode } returns MutableStateFlow(true)
            },
            profileManager = mockk<ProfileManager> { every { activeProfileId } returns MutableStateFlow(1) },
            mappingStorage = storage,
            settingsDataStore = mockk<TraktSettingsDataStore> {
                every { continueWatchingDaysCap } returns flowOf(TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
            },
            authDataStore = mockk<TraktAuthDataStore> { every { isEffectivelyAuthenticated } returns flowOf(true) }
        )
    }

    private class MemoryMappingStorage : TraktEpisodeMappingStorage {
        val payloads = ConcurrentHashMap<Int, String>()

        override suspend fun load(profileId: Int): String? = payloads[profileId]

        override suspend fun save(profileId: Int, payload: String) {
            payloads[profileId] = payload
        }
    }
}
