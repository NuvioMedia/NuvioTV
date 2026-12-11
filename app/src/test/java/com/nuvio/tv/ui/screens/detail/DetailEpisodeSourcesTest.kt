package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Details' episode inputs: read from the resolved active profile, never the default one, and tagged with it. */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailEpisodeSourcesTest {
    private val activeProfileIds = MutableStateFlow(1)
    private val ready = MutableStateFlow(false)
    private val profileManager = mockk<ProfileManager> {
        every { activeProfileId } returns activeProfileIds
        every { activeProfileReady } returns ready
    }

    // Profile 3 has watched S1E1 and is half way through S1E2; the default profile 1 has watched nothing.
    private val watched = mapOf(1 to emptySet(), 3 to setOf(1 to 1))
    private val progress = mapOf(1 to emptyMap(), 3 to mapOf((1 to 2) to episodeProgress(season = 1, episode = 2)))
    private val watchedItems = mockk<WatchedItemsPreferences> {
        every { getWatchedEpisodesForContent(SHOW, any()) } answers { flowOf(watched.getValue(secondArg())) }
    }
    private val progressRepository = mockk<WatchProgressRepository> {
        every { getAllEpisodeProgress(SHOW, any()) } answers { flowOf(progress.getValue(secondArg())) }
        // Like the repository's own overload, this one follows the active profile.
        every { getAllEpisodeProgress(SHOW) } returns activeProfileIds.flatMapLatest { flowOf(progress.getValue(it)) }
    }
    private val sources = DetailEpisodeSources(profileManager, watchedItems, progressRepository)

    @Test
    fun `a Details opened before the active profile is resolved shows the resolved profile's episodes, then each next profile's`() = runTest {
        val seen = mutableListOf<ProfileScoped<Pair<Set<Pair<Int, Int>>, Map<Pair<Int, Int>, WatchProgress>>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sources.watchedEpisodes(SHOW).collect { seen += it }
        }
        runCurrent()
        assertEquals("read before the persisted profile was resolved: $seen", 0, seen.size)

        // Cold start or restore: the persisted active profile 3 is resolved.
        activeProfileIds.value = 3
        ready.value = true
        runCurrent()
        assertEquals(listOf(ProfileScoped(3, watched.getValue(3) to progress.getValue(3))), seen)

        // A switch to profile 1.
        activeProfileIds.value = 1
        runCurrent()
        assertEquals(ProfileScoped(1, watched.getValue(1) to progress.getValue(1)), seen.last())
    }

    @Test
    fun `episode progress is read for the resolved profile only`() = runTest {
        val seen = mutableListOf<ProfileScoped<Map<Pair<Int, Int>, WatchProgress>>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sources.episodeProgress(SHOW).collect { seen += it }
        }
        runCurrent()
        activeProfileIds.value = 3
        ready.value = true
        runCurrent()

        assertEquals(listOf(ProfileScoped(3, progress.getValue(3))), seen)
    }

    private fun episodeProgress(season: Int, episode: Int) = WatchProgress(
        contentId = SHOW,
        contentType = "series",
        name = "Show",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$SHOW:$season:$episode",
        season = season,
        episode = episode,
        episodeTitle = null,
        position = 600_000L,
        duration = 1_200_000L,
        lastWatched = 1_000L
    )

    private companion object {
        const val SHOW = "tt_show"
    }
}
