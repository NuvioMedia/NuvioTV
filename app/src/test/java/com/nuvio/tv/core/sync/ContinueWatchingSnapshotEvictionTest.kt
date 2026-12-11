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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
        realCache.saveInProgressSnapshot(listOf(inProgress("movie_kept"), inProgress("movie_deleted")), force = true, profileId = 1)
        realCache.saveNextUpSnapshot(listOf(nextUp("kept"), nextUp("deleted")), force = true, profileId = 1)
        val pipelineNextUp = listOf(nextUp("kept"), nextUp("new_from_pipeline"))
        var pipelineSave: Job? = null
        // Home's pipeline saves profile 1's Next Up snapshot. It is started without dispatching, so it runs
        // here until it waits for the cache lock: with the lock held it queues behind the eviction, with
        // the lock free it is stored before this returns.
        fun startPipelineSave() {
            if (pipelineSave != null) return
            pipelineSave = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.UNDISPATCHED) {
                realCache.saveNextUpSnapshot(pipelineNextUp, force = true, profileId = 1)
            }
        }
        // The eviction works on the real cache. The pipeline save starts right after the eviction's Next Up
        // read if the eviction reads and writes through separate calls, and otherwise while the cache filters
        // the Next Up rows it read: inside its lock if it holds one lock throughout, between its read and its
        // write if it takes the lock twice.
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            coEvery { getInProgressSnapshot(1) } coAnswers { realCache.getInProgressSnapshot(1) }
            coEvery { getNextUpSnapshot(1) } coAnswers { realCache.getNextUpSnapshot(1).also { startPipelineSave() } }
            coEvery { saveInProgressSnapshot(any(), any(), any()) } coAnswers {
                realCache.saveInProgressSnapshot(firstArg(), secondArg(), thirdArg())
            }
            coEvery { saveNextUpSnapshot(any(), any(), any()) } coAnswers {
                realCache.saveNextUpSnapshot(firstArg(), secondArg(), thirdArg())
            }
            coEvery { retainSnapshotEntries(1, any()) } coAnswers {
                val keep = secondArg<Set<String>>()
                realCache.retainSnapshotEntries(1, SaveWhileFilteringNextUp(keep, nextUpIds = setOf("kept", "deleted"), ::startPipelineSave))
            }
        }
        val watchProgressPreferences = mockk<WatchProgressPreferences> {
            coEvery { getAllRawEntries(1) } returns mapOf(
                "movie_kept" to progress("movie_kept"),
                "kept" to progress("kept"),
                "new_from_pipeline" to progress("new_from_pipeline")
            )
        }

        evictDeletedContinueWatchingSnapshots(
            profileId = 1,
            watchProgressPreferences = watchProgressPreferences,
            cwEnrichmentCache = cache
        )
        val save = pipelineSave
        assertTrue("the pipeline save never started", save != null)
        save!!.join()

        assertEquals(listOf("kept", "new_from_pipeline"), realCache.getNextUpSnapshot(1).map { it.contentId })
        assertEquals(listOf("movie_kept"), realCache.getInProgressSnapshot(1).map { it.contentId })
    }

    /** The ids to keep; the first lookup of a Next Up row's id starts the pipeline save. */
    private class SaveWhileFilteringNextUp(
        private val keep: Set<String>,
        private val nextUpIds: Set<String>,
        private val onNextUpLookup: () -> Unit
    ) : Set<String> by keep {
        override fun contains(element: String): Boolean {
            if (element in nextUpIds) onNextUpLookup()
            return element in keep
        }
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
