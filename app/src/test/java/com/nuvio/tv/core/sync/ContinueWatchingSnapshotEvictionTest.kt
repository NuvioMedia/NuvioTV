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
import org.junit.Assert.assertTrue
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

    @Test
    fun `a Next Up snapshot saved while the eviction runs is not overwritten with rows read before it`() = runBlocking {
        val dir = Files.createTempDirectory("cw_sync_eviction_race").toFile().also { tempDirs += it }
        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns dir
        }
        val profileManager = mockk<ProfileManager>(relaxed = true) {
            every { activeProfileId } returns MutableStateFlow(1)
        }
        val realCache = ContinueWatchingEnrichmentCache(context, profileManager)
        realCache.saveInProgressSnapshot(listOf(inProgress("kept"), inProgress("deleted")), force = true, profileId = 1)
        realCache.saveNextUpSnapshot(listOf(nextUp("kept"), nextUp("deleted")), force = true, profileId = 1)
        val pipelineNextUp = listOf(nextUp("kept"), nextUp("new_from_pipeline"))
        var pipelineSaved = false
        suspend fun pipelineSave() {
            if (pipelineSaved) return
            pipelineSaved = true
            realCache.saveNextUpSnapshot(pipelineNextUp, force = true, profileId = 1)
        }
        // The eviction works on the real cache. Home's pipeline saves profile 1's Next Up snapshot as soon
        // as the eviction lets go of the cache: right after its Next Up read if it reads and writes
        // separately, or once the whole eviction has run if it holds the cache throughout.
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            coEvery { getInProgressSnapshot(1) } coAnswers { realCache.getInProgressSnapshot(1) }
            coEvery { getNextUpSnapshot(1) } coAnswers { realCache.getNextUpSnapshot(1).also { pipelineSave() } }
            coEvery { saveInProgressSnapshot(any(), any(), any()) } coAnswers {
                realCache.saveInProgressSnapshot(firstArg(), secondArg(), thirdArg())
            }
            coEvery { saveNextUpSnapshot(any(), any(), any()) } coAnswers {
                realCache.saveNextUpSnapshot(firstArg(), secondArg(), thirdArg())
            }
            coEvery { retainSnapshotEntries(1, any()) } coAnswers {
                realCache.retainSnapshotEntries(1, secondArg())
                pipelineSave()
            }
        }
        val watchProgressPreferences = mockk<WatchProgressPreferences> {
            coEvery { getAllRawEntries(1) } returns mapOf(
                "kept" to progress("kept"),
                "new_from_pipeline" to progress("new_from_pipeline")
            )
        }

        evictDeletedContinueWatchingSnapshots(
            profileId = 1,
            watchProgressPreferences = watchProgressPreferences,
            cwEnrichmentCache = cache
        )

        assertTrue(pipelineSaved)
        assertEquals(listOf("kept", "new_from_pipeline"), realCache.getNextUpSnapshot(1).map { it.contentId })
        assertEquals(listOf("kept"), realCache.getInProgressSnapshot(1).map { it.contentId })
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
