package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.cachedInProgress
import com.nuvio.tv.cachedNextUp
import com.nuvio.tv.profileManagerMock
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

class ContinueWatchingEnrichmentCacheProfileTest {
    private val dir: File = Files.createTempDirectory("cw_cache_profile").toFile()
    private val cwDir = File(dir, "cw_enrichment")
    private val activeProfileIds = MutableStateFlow(1)
    private val deletedProfiles: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val cache = ContinueWatchingEnrichmentCache(
        mockk<Context>(relaxed = true) { every { filesDir } returns dir },
        profileManagerMock(activeProfileIds, deleted = { it in deletedProfiles })
    )

    @After
    fun tearDown() { dir.deleteRecursively() }

    @Test
    fun `the in-memory snapshot is keyed on the profile written, not the active one`() = runBlocking {
        val p1InProgress = listOf(cachedInProgress("tt_p1"))
        val p1NextUp = listOf(cachedNextUp("tt_p1_next"))
        val p2InProgress = listOf(cachedInProgress("tt_p2"))
        activeProfileIds.value = 2
        cache.saveInProgressSnapshot(p2InProgress, force = true, profileId = 2)
        cache.saveInProgressSnapshot(p1InProgress, force = true, profileId = 1)
        cache.saveNextUpSnapshot(p1NextUp, force = true, profileId = 1)
        // Match length and timestamp so only the profile key distinguishes memory from profile 2's file.
        assertEquals(File(cwDir, "inprogress_1.json").length(), File(cwDir, "inprogress_2.json").length())
        assertTrue(File(cwDir, "inprogress_2.json").setLastModified(File(cwDir, "inprogress_1.json").lastModified()))

        assertEquals(p2InProgress, cache.getInProgressSnapshot(2))
        assertEquals(p1InProgress, cache.getInProgressSnapshot(1))
        assertEquals(p1NextUp, cache.getNextUpSnapshot(1))
        assertEquals(emptyList<CachedNextUpItem>(), cache.getNextUpSnapshot(2))
    }

    @Test
    fun `no-next-up seeds and premiere enrichments are saved to and read from the named profile`() = runBlocking {
        activeProfileIds.value = 2
        val p1Seeds = mapOf("tt_p1|1|3" to 9_999_999L)
        val p1Premieres = listOf(CachedPremiereEnrichment(key = "tt_p1|tt_p1:1:1", episodeTitle = "Pilot"))
        cache.saveNoNextUpSeeds(p1Seeds, profileId = 1)
        cache.savePremiereEnrichments(p1Premieres, profileId = 1)

        assertEquals(emptyList<String>(), cwDir.list().orEmpty().filter { it.endsWith("_2.json") })
        assertEquals(emptyMap<String, Long>(), cache.getNoNextUpSeeds(2))
        assertEquals(emptyList<CachedPremiereEnrichment>(), cache.getPremiereEnrichments(2))
        assertEquals(p1Seeds, cache.getNoNextUpSeeds(1))
        assertEquals(p1Premieres, cache.getPremiereEnrichments(1))
    }

    @Test
    fun `saves pinned to a deleted profile do not recreate its files, and a profile reusing the id saves again`() = runBlocking {
        deletedProfiles += 3
        cache.saveInProgressSnapshot(listOf(cachedInProgress("tt_movie")), force = true, profileId = 3)
        cache.saveNextUpSnapshot(listOf(cachedNextUp("tt_show")), force = true, profileId = 3)
        cache.saveNoNextUpSeeds(mapOf("tt_show" to 1L), profileId = 3)
        cache.savePremiereEnrichments(listOf(CachedPremiereEnrichment(key = "tt_show|tt_show:1:1")), profileId = 3)
        assertEquals(emptyList<String>(), cwDir.list().orEmpty().filter { it.endsWith("_3.json") })

        deletedProfiles -= 3
        cache.saveInProgressSnapshot(listOf(cachedInProgress("tt_new")), force = true, profileId = 3)
        assertEquals(listOf("tt_new"), cache.getInProgressSnapshot(3).map { it.contentId })
    }

    @Test
    fun `the manual clear deletes the files of the profile it was asked for, not the active one`() = runBlocking {
        for (pid in listOf(1, 2)) {
            cache.saveInProgressSnapshot(listOf(cachedInProgress("tt_movie_$pid")), force = true, profileId = pid)
            cache.saveNextUpSnapshot(listOf(cachedNextUp("tt_show_$pid")), force = true, profileId = pid)
            cache.saveNoNextUpSeeds(mapOf("tt_show_$pid" to 1L), profileId = pid)
        }
        activeProfileIds.value = 2

        cache.clearAll(profileId = 1)

        listOf("inprogress_1.json", "nextup_1.json", "nonextup_1.json").forEach { assertFalse(File(cwDir, it).exists()) }
        assertTrue(File(cwDir, "inprogress_2.json").exists())
        assertEquals(listOf("tt_movie_2"), cache.getInProgressSnapshot(2).map { it.contentId })
        assertEquals(listOf("tt_show_2"), cache.getNextUpSnapshot(2).map { it.contentId })
        assertEquals(mapOf("tt_show_2" to 1L), cache.getNoNextUpSeeds(2))
    }
}
