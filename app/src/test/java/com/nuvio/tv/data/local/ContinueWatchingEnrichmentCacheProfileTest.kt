package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.core.profile.ProfileManager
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
        mockk<ProfileManager>(relaxed = true) {
            every { activeProfileId } returns activeProfileIds
            every { isProfileDeleted(any()) } answers { firstArg<Int>() in deletedProfiles }
        }
    )

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `saves pinned to a deleted profile do not recreate its files, and a profile reusing the id saves again`() = runBlocking {
        // Profile 3 was deleted while a pipeline that captured it was still running.
        deletedProfiles += 3

        cache.saveInProgressSnapshot(listOf(inProgress("tt_movie")), force = true, profileId = 3)
        cache.saveNextUpSnapshot(listOf(nextUp("tt_show")), force = true, profileId = 3)
        cache.saveNoNextUpSeeds(mapOf("tt_show" to 1L), profileId = 3)
        cache.savePremiereEnrichments(listOf(CachedPremiereEnrichment(key = "tt_show|tt_show:1:1")), profileId = 3)

        assertEquals(emptyList<String>(), cwDir.list().orEmpty().filter { it.endsWith("_3.json") })

        // A new profile is created with id 3.
        deletedProfiles -= 3
        cache.saveInProgressSnapshot(listOf(inProgress("tt_new")), force = true, profileId = 3)
        assertEquals(listOf("tt_new"), cache.getInProgressSnapshot(3).map { it.contentId })
    }

    @Test
    fun `the manual clear deletes the files of the profile it was asked for, not the active one`() = runBlocking {
        for (profileId in listOf(1, 2)) {
            cache.saveInProgressSnapshot(listOf(inProgress("tt_movie_$profileId")), force = true, profileId = profileId)
            cache.saveNextUpSnapshot(listOf(nextUp("tt_show_$profileId")), force = true, profileId = profileId)
            cache.saveNoNextUpSeeds(mapOf("tt_show_$profileId" to 1L), profileId = profileId)
        }
        // The user asked on profile 1; profile 2 became active before the clear took the lock.
        activeProfileIds.value = 2

        cache.clearAll(profileId = 1)

        assertFalse(File(cwDir, "inprogress_1.json").exists())
        assertFalse(File(cwDir, "nextup_1.json").exists())
        assertFalse(File(cwDir, "nonextup_1.json").exists())
        assertTrue(File(cwDir, "inprogress_2.json").exists())
        assertEquals(listOf("tt_movie_2"), cache.getInProgressSnapshot(2).map { it.contentId })
        assertEquals(listOf("tt_show_2"), cache.getNextUpSnapshot(2).map { it.contentId })
        assertEquals(mapOf("tt_show_2" to 1L), cache.getNoNextUpSeeds(2))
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
