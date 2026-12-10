package com.nuvio.tv.core.sync

import android.content.Context
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CachedInProgressItem
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.domain.model.WatchProgress
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ContinueWatchingSnapshotEvictionTest {
    private val tempDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    @Test
    fun `sync eviction filters the synced profile's snapshots and leaves the active profile's alone`() = runBlocking {
        val dir = Files.createTempDirectory("cw_sync_eviction").toFile().also { tempDirs += it }
        val activeProfile = MutableStateFlow(1)
        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns dir
        }
        val profileManager = mockk<ProfileManager>(relaxed = true) {
            every { activeProfileId } returns activeProfile
        }
        val cache = ContinueWatchingEnrichmentCache(context, profileManager)
        cache.saveInProgressSnapshot(listOf(inProgress("p1_kept"), inProgress("p1_deleted")), force = true, profileId = 1)
        cache.saveNextUpSnapshot(listOf(nextUp("p1_kept"), nextUp("p1_deleted")), force = true, profileId = 1)
        val profile2InProgress = listOf(inProgress("p2_item"))
        val profile2NextUp = listOf(nextUp("p2_item"))
        cache.saveInProgressSnapshot(profile2InProgress, force = true, profileId = 2)
        cache.saveNextUpSnapshot(profile2NextUp, force = true, profileId = 2)
        val watchProgressPreferences = mockk<WatchProgressPreferences> {
            coEvery { getAllRawEntries(1) } returns mapOf("p1_kept" to progress("p1_kept"))
        }

        // The sync captured profile 1, but the user has switched to profile 2 before the eviction runs.
        activeProfile.value = 2
        evictDeletedContinueWatchingSnapshots(
            profileId = 1,
            watchProgressPreferences = watchProgressPreferences,
            cwEnrichmentCache = cache
        )

        assertEquals(listOf("p1_kept"), cache.getInProgressSnapshot(1).map { it.contentId })
        assertEquals(listOf("p1_kept"), cache.getNextUpSnapshot(1).map { it.contentId })
        assertEquals(profile2InProgress, cache.getInProgressSnapshot(2))
        assertEquals(profile2NextUp, cache.getNextUpSnapshot(2))
    }

    private fun progress(contentId: String) = WatchProgress(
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
        lastWatched = 1_000L
    )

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
        lastWatched = 1_000L,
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
