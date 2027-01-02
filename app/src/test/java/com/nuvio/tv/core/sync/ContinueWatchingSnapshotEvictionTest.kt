package com.nuvio.tv.core.sync

import android.content.Context
import com.nuvio.tv.cachedInProgress
import com.nuvio.tv.cachedNextUp
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.profileManagerMock
import com.nuvio.tv.testWatchProgress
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
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ContinueWatchingSnapshotEvictionTest {
    private val dir: File = Files.createTempDirectory("cw_sync_eviction").toFile()

    @After
    fun tearDown() { dir.deleteRecursively() }

    @Test
    fun `the eviction filters only the synced profile's snapshots and keeps a Next Up snapshot saved meanwhile`() = runBlocking {
        // Sync captured profile 1; profile 2 is now active.
        val realCache = ContinueWatchingEnrichmentCache(
            mockk<Context>(relaxed = true) { every { filesDir } returns dir },
            profileManagerMock(MutableStateFlow(2))
        )
        realCache.saveInProgressSnapshot(listOf(cachedInProgress("movie_kept"), cachedInProgress("movie_deleted")), force = true, profileId = 1)
        realCache.saveNextUpSnapshot(listOf(cachedNextUp("kept"), cachedNextUp("deleted")), force = true, profileId = 1)
        val p2InProgress = listOf(cachedInProgress("p2_item"))
        val p2NextUp = listOf(cachedNextUp("p2_item"))
        realCache.saveInProgressSnapshot(p2InProgress, force = true, profileId = 2)
        realCache.saveNextUpSnapshot(p2NextUp, force = true, profileId = 2)
        val pipelineNextUp = listOf(cachedNextUp("kept"), cachedNextUp("new_from_pipeline"), cachedNextUp("movie_kept"))
        var pipelineSave: Job? = null
        fun startPipelineSave() {
            if (pipelineSave != null) return
            pipelineSave = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.UNDISPATCHED) {
                realCache.saveNextUpSnapshot(pipelineNextUp, force = true, profileId = 1)
            }
        }
        val cache = mockk<ContinueWatchingEnrichmentCache> {
            coEvery { getInProgressSnapshot(1) } coAnswers { realCache.getInProgressSnapshot(1) }
            coEvery { getNextUpSnapshot(1) } coAnswers { realCache.getNextUpSnapshot(1).also { startPipelineSave() } }
            coEvery { saveInProgressSnapshot(any(), any(), any()) } coAnswers { realCache.saveInProgressSnapshot(firstArg(), secondArg(), thirdArg()) }
            coEvery { saveNextUpSnapshot(any(), any(), any()) } coAnswers { realCache.saveNextUpSnapshot(firstArg(), secondArg(), thirdArg()) }
            coEvery { retainSnapshotEntries(1, any()) } coAnswers {
                realCache.retainSnapshotEntries(1, SaveWhileFilteringNextUp(secondArg(), setOf("kept", "deleted"), ::startPipelineSave))
            }
        }
        val prefs = mockk<WatchProgressPreferences> {
            coEvery { getAllRawEntries(1) } returns listOf("movie_kept", "kept", "new_from_pipeline").associateWith { testWatchProgress(it) }
        }

        evictDeletedContinueWatchingSnapshots(profileId = 1, watchProgressPreferences = prefs, cwEnrichmentCache = cache)
        assertNotNull("the pipeline save never started", pipelineSave)
        pipelineSave!!.join()

        assertEquals(pipelineNextUp, realCache.getNextUpSnapshot(1))
        assertEquals(listOf("movie_kept"), realCache.getInProgressSnapshot(1).map { it.contentId })
        assertEquals(p2InProgress, realCache.getInProgressSnapshot(2))
        assertEquals(p2NextUp, realCache.getNextUpSnapshot(2))

        coEvery { prefs.getAllRawEntries(1) } returns listOf("movie_kept", "kept").associateWith { testWatchProgress(it) }
        evictDeletedContinueWatchingSnapshots(profileId = 1, watchProgressPreferences = prefs, cwEnrichmentCache = cache)
        assertEquals(listOf("kept", "movie_kept"), realCache.getNextUpSnapshot(1).map { it.contentId })
    }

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
}
