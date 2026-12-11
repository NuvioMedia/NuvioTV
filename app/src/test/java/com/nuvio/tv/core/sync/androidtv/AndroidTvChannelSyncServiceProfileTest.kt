package com.nuvio.tv.core.sync.androidtv

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.domain.model.WatchProgress
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidTvChannelSyncServiceProfileTest {

    @Test
    fun `the launcher channel shows one profile's rows when a switch lands between its two snapshot reads`() = runBlocking {
        val activeProfile = MutableStateFlow(1)
        val inProgress = mapOf(1 to listOf(inProgress("tt_p1_movie")), 2 to listOf(inProgress("tt_p2_movie")))
        val nextUp = mapOf(1 to listOf(nextUp("tt_p1_show")), 2 to listOf(nextUp("tt_p2_show")))
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            // The switch to profile 2 lands while the in-progress snapshot is read.
            coEvery { getInProgressSnapshot() } coAnswers {
                inProgress.getValue(activeProfile.value).also { activeProfile.value = 2 }
            }
            coEvery { getInProgressSnapshot(any()) } coAnswers {
                inProgress.getValue(firstArg()).also { activeProfile.value = 2 }
            }
            coEvery { getNextUpSnapshot() } coAnswers { nextUp.getValue(activeProfile.value) }
            coEvery { getNextUpSnapshot(any()) } coAnswers { nextUp.getValue(firstArg()) }
        }
        val manager = mockk<AndroidTvChannelManager>(relaxed = true)
        val layoutPreferences = mockk<LayoutPreferenceDataStore> {
            every { customPosterUrlPattern } returns flowOf("")
            every { customPosterEnabledScreens } returns flowOf(emptySet())
        }
        val service = AndroidTvChannelSyncService(
            context = mockk(relaxed = true),
            manager = manager,
            cwEnrichmentCache = cache,
            layoutPreferenceDataStore = layoutPreferences,
            traktSettingsDataStore = mockk(relaxed = true),
            tvRecommendationManager = mockk(relaxed = true),
            profileManager = mockk<ProfileManager> {
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns MutableStateFlow(true)
            }
        )

        service.reconcileFromCache(
            AndroidTvChannelSyncService.ChannelSettingsSnapshot(
                daysCap = TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL,
                dismissedNextUp = emptySet(),
                useEpisodeThumbnails = false
            )
        )

        val reconciled = slot<List<WatchProgress>>()
        coVerify(exactly = 1) { manager.reconcile(capture(reconciled)) }
        assertEquals(setOf("tt_p1_movie", "tt_p1_show"), reconciled.captured.map { it.contentId }.toSet())
    }

    @Test
    fun `a reconcile in a cold process waits for the persisted profile instead of reading the default one`() = runBlocking {
        // The boot job runs before the persisted active profile (3) is resolved; until then it is the default 1.
        val activeProfile = MutableStateFlow(1)
        val ready = MutableStateFlow(false)
        val inProgress = mapOf(1 to listOf(inProgress("tt_p1_movie")), 3 to listOf(inProgress("tt_p3_movie")))
        val nextUp = mapOf(1 to listOf(nextUp("tt_p1_show")), 3 to listOf(nextUp("tt_p3_show")))
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            coEvery { getInProgressSnapshot(any()) } coAnswers { inProgress.getValue(firstArg()) }
            coEvery { getNextUpSnapshot(any()) } coAnswers { nextUp.getValue(firstArg()) }
        }
        val manager = mockk<AndroidTvChannelManager>(relaxed = true)
        val service = AndroidTvChannelSyncService(
            context = mockk(relaxed = true),
            manager = manager,
            cwEnrichmentCache = cache,
            layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore> {
                every { customPosterUrlPattern } returns flowOf("")
                every { customPosterEnabledScreens } returns flowOf(emptySet())
            },
            traktSettingsDataStore = mockk(relaxed = true),
            tvRecommendationManager = mockk(relaxed = true),
            profileManager = mockk<ProfileManager> {
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns ready
            }
        )

        val reconcile = launch(start = CoroutineStart.UNDISPATCHED) {
            service.reconcileFromCache(
                AndroidTvChannelSyncService.ChannelSettingsSnapshot(
                    daysCap = TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL,
                    dismissedNextUp = emptySet(),
                    useEpisodeThumbnails = false
                )
            )
        }
        activeProfile.value = 3
        ready.value = true
        reconcile.join()

        val reconciled = slot<List<WatchProgress>>()
        coVerify(exactly = 1) { manager.reconcile(capture(reconciled)) }
        assertEquals(setOf("tt_p3_movie", "tt_p3_show"), reconciled.captured.map { it.contentId }.toSet())
    }

    @Test
    fun `a cold reconcile without settings reads them for the persisted profile, not the default one`() = runBlocking {
        // The boot job passes no settings. Until the persisted active profile (3) is resolved, the settings
        // flows follow the default profile 1, whose days cap (1 day) and dismissed key would hide profile
        // 3's rows and whose thumbnail choice differs.
        val activeProfile = MutableStateFlow(1)
        val ready = MutableStateFlow(false)
        val daysCap = mapOf(1 to 1, 3 to TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL)
        val dismissed = mapOf(1 to setOf("tt_p3_show"), 3 to emptySet())
        val episodeThumbnails = mapOf(1 to true, 3 to false)
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            coEvery { getInProgressSnapshot(3) } returns listOf(
                inProgress("tt_p3_movie").copy(backdrop = "backdrop", episodeThumbnail = "thumbnail")
            )
            coEvery { getNextUpSnapshot(3) } returns listOf(nextUp("tt_p3_show"))
        }
        val manager = mockk<AndroidTvChannelManager>(relaxed = true)
        val service = AndroidTvChannelSyncService(
            context = mockk(relaxed = true),
            manager = manager,
            cwEnrichmentCache = cache,
            layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore> {
                every { customPosterUrlPattern } returns flowOf("")
                every { customPosterEnabledScreens } returns flowOf(emptySet())
                every { useEpisodeThumbnailsInCw } returns activeProfile.map { episodeThumbnails.getValue(it) }
            },
            traktSettingsDataStore = mockk<TraktSettingsDataStore> {
                every { continueWatchingDaysCap } returns activeProfile.map { daysCap.getValue(it) }
                every { dismissedNextUpKeys } returns activeProfile.map { dismissed.getValue(it) }
            },
            tvRecommendationManager = mockk(relaxed = true),
            profileManager = mockk<ProfileManager> {
                every { activeProfileId } returns activeProfile
                every { activeProfileReady } returns ready
            }
        )

        val reconcile = launch(start = CoroutineStart.UNDISPATCHED) { service.reconcileFromCache() }
        activeProfile.value = 3
        ready.value = true
        reconcile.join()

        val reconciled = slot<List<WatchProgress>>()
        coVerify(exactly = 1) { manager.reconcile(capture(reconciled)) }
        assertEquals(setOf("tt_p3_movie", "tt_p3_show"), reconciled.captured.map { it.contentId }.toSet())
        assertEquals("backdrop", reconciled.captured.single { it.contentId == "tt_p3_movie" }.backdrop)
    }

    private fun inProgress(contentId: String) = CachedInProgressItem(
        contentId = contentId,
        contentType = "movie",
        name = contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = contentId,
        season = null,
        episode = null,
        episodeTitle = null,
        position = 30_000L,
        duration = 120_000L,
        lastWatched = 2_000L,
        progressPercent = 0.25f
    )

    private fun nextUp(contentId: String) = CachedNextUpItem(
        contentId = contentId,
        contentType = "series",
        name = contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:1:2",
        season = 1,
        episode = 2,
        episodeTitle = "Ep 2",
        thumbnail = null,
        lastWatched = 1_000L,
        sortTimestamp = 1_000L
    )
}
