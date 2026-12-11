package com.nuvio.tv.core.profile

import android.content.Context
import com.nuvio.tv.data.local.CachedNextUpItem
import com.nuvio.tv.data.local.ContinueWatchingEnrichmentCache
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfileManagerRemovedProfileDataTest {

    private lateinit var tempDir: File
    private lateinit var context: Context
    private lateinit var profileDataStore: ProfileDataStore
    private lateinit var factory: ProfileDataStoreFactory
    private lateinit var credentialStore: ProfileScopedCredentialStore
    private lateinit var manager: ProfileManager
    private val storedProfiles = MutableStateFlow(listOf(profile(1), profile(2), profile(3)))

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("profile_manager_test").toFile()
        context = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempDir
        }
        profileDataStore = mockk<ProfileDataStore>(relaxed = true) {
            every { profilesList } returns storedProfiles
            every { activeProfileId } returns flowOf(1)
            every { hasEverSelectedProfile } returns flowOf(true)
            every { rememberLastProfileEnabled } returns flowOf(false)
            every { confirmExitEnabled } returns flowOf(false)
            every { startupSplashEnabled } returns flowOf(true)
        }
        coEvery { profileDataStore.replaceAllProfiles(any()) } answers { storedProfiles.value = firstArg() }
        coEvery { profileDataStore.deleteProfile(any()) } answers {
            storedProfiles.value = storedProfiles.value.filterNot { it.id == firstArg<Int>() }
        }
        factory = mockk(relaxed = true)
        credentialStore = mockk(relaxed = true)
        manager = ProfileManager(profileDataStore, factory, setOf(credentialStore), context)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `profiles removed on another device lose their local data`() = runTest {
        val removed = profileFiles(2)
        val kept = profileFiles(3) + file("datastore/library_preferences.preferences_pb")

        manager.replaceAllProfiles(listOf(profile(1), profile(3)))

        removed.forEach { assertFalse("${it.path} should be deleted", it.exists()) }
        kept.forEach { assertTrue("${it.path} should be kept", it.exists()) }
        verify(exactly = 1) { credentialStore.removeProfile(2) }
        verify(exactly = 0) { credentialStore.removeProfile(3) }
        coVerify(exactly = 1) { factory.clearProfile(2) }
    }

    @Test
    fun `profiles added on another device are not treated as deleted`() = runTest {
        manager.replaceAllProfiles(listOf(profile(1), profile(2), profile(3), profile(4)))

        verify(exactly = 1) { factory.markProfileCreated(4) }
        verify(exactly = 0) { credentialStore.removeProfile(any()) }
        coVerify(exactly = 0) { factory.clearProfile(any()) }
    }

    @Test
    fun `deleting a profile removes its shadow copies and Continue Watching cache`() = runTest {
        manager.profiles.first { profiles -> profiles.any { it.id == 2 } }
        val removed = profileFiles(2)
        val kept = profileFiles(3)

        manager.deleteProfile(2)

        removed.forEach { assertFalse("${it.path} should be deleted", it.exists()) }
        kept.forEach { assertTrue("${it.path} should be kept", it.exists()) }
        verify(exactly = 1) { credentialStore.removeProfile(2) }
    }

    @Test
    fun `a sync listing an id whose local delete has not finished lets that profile's writes through`() = runTest {
        val realFactory = ProfileDataStoreFactory(context)
        val manager = ProfileManager(profileDataStore, realFactory, setOf(credentialStore), context)
        // Profile 3's local delete marked its id deleted but has not removed it from the list yet.
        realFactory.clearProfile(3)

        manager.replaceAllProfiles(listOf(profile(1), profile(2), profile(3)))

        assertFalse(realFactory.isProfileDeleted(3))
    }

    @Test
    fun `a profile reusing a deleted id has its writes stored from the moment a sync lists it`() = runTest {
        val realFactory = ProfileDataStoreFactory(context)
        val manager = ProfileManager(profileDataStore, realFactory, setOf(credentialStore), context)
        val cache = ContinueWatchingEnrichmentCache(context, manager)
        manager.profiles.first { profiles -> profiles.any { it.id == 3 } }
        manager.deleteProfile(3)
        assertTrue(realFactory.isProfileDeleted(3))
        // Another device created a profile with id 3. A screen that reacts to the new list writes for it
        // at once, before replaceAllProfiles returns.
        coEvery { profileDataStore.replaceAllProfiles(any()) } coAnswers {
            storedProfiles.value = firstArg()
            cache.saveNextUpSnapshot(listOf(nextUp("tt_new_profile_3")), force = true, profileId = 3)
        }

        manager.replaceAllProfiles(listOf(profile(1), profile(2), profile(3)))

        assertEquals(listOf("tt_new_profile_3"), cache.getNextUpSnapshot(3).map { it.contentId })
    }

    @Test
    fun `a profile delete finishes when its caller is cancelled after the data started going`() = runBlocking {
        val clearing = CompletableDeferred<Unit>()
        val releaseClear = CompletableDeferred<Unit>()
        val markedDeleted = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        val gatedFactory = mockk<ProfileDataStoreFactory>(relaxed = true) {
            coEvery { clearProfile(2) } coAnswers {
                markedDeleted += 2
                clearing.complete(Unit)
                releaseClear.await()
            }
            every { isProfileDeleted(any()) } answers { firstArg<Int>() in markedDeleted }
        }
        val manager = ProfileManager(profileDataStore, gatedFactory, setOf(credentialStore), context)
        manager.profiles.first { profiles -> profiles.any { it.id == 2 } }

        val deletion = launch(Dispatchers.Default) { manager.deleteProfile(2) }
        clearing.await()
        // Back is pressed while the profile's data is being cleared: the caller's scope is cancelled.
        deletion.cancel()
        releaseClear.complete(Unit)
        deletion.join()

        assertTrue(manager.isProfileDeleted(2))
        assertTrue("a profile marked deleted is still listed", storedProfiles.value.none { it.id == 2 })
        coVerify(exactly = 1) { profileDataStore.deleteProfile(2) }
    }

    @Test
    fun `a removed profile's credentials are cleared off the caller's thread`() = runBlocking {
        // Credential stores write synchronously; a delete is started from a screen's main thread.
        val io = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "profile-io") }
            .asCoroutineDispatcher()
        try {
            val removedOn = java.util.concurrent.ConcurrentHashMap<Int, String>()
            every { credentialStore.removeProfile(any()) } answers {
                // Without the " @coroutine#n" suffix that coroutine debug mode adds to the name.
                removedOn[firstArg()] = Thread.currentThread().name.substringBefore(" @coroutine")
            }
            val manager = ProfileManager(profileDataStore, factory, setOf(credentialStore), context, io)
            manager.profiles.first { profiles -> profiles.any { it.id == 2 } }

            manager.deleteProfile(2)
            // Profile 3 was deleted on another device.
            manager.replaceAllProfiles(listOf(profile(1)))

            assertEquals(mapOf(2 to "profile-io", 3 to "profile-io"), removedOn.toMap())
        } finally {
            io.close()
        }
    }

    @Test
    fun `a removed profile's files are removed on the manager's dispatcher`() = runBlocking {
        val io = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "profile-io") }
            .asCoroutineDispatcher()
        try {
            val clearedOn = java.util.concurrent.ConcurrentHashMap<Int, String>()
            coEvery { factory.clearProfile(any()) } coAnswers {
                // Without the " @coroutine#n" suffix that coroutine debug mode adds to the name.
                clearedOn[firstArg()] = Thread.currentThread().name.substringBefore(" @coroutine")
            }
            val manager = ProfileManager(profileDataStore, factory, setOf(credentialStore), context, io)
            manager.profiles.first { profiles -> profiles.any { it.id == 2 } }

            manager.deleteProfile(2)
            // Profile 3 was deleted on another device.
            manager.replaceAllProfiles(listOf(profile(1)))

            assertEquals(mapOf(2 to "profile-io", 3 to "profile-io"), clearedOn.toMap())
        } finally {
            io.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a sync that lands during a local delete never leaves the id unlisted and unmarked`() = runTest {
        val realFactory = ProfileDataStoreFactory(context)
        val manager = ProfileManager(
            profileDataStore, realFactory, setOf(credentialStore), context, StandardTestDispatcher(testScheduler)
        )
        val unlisting = CompletableDeferred<Unit>()
        val releaseUnlist = CompletableDeferred<Unit>()
        coEvery { profileDataStore.deleteProfile(2) } coAnswers {
            unlisting.complete(Unit)
            releaseUnlist.await()
            storedProfiles.value = storedProfiles.value.filterNot { it.id == 2 }
        }
        advanceUntilIdle()
        assertTrue(manager.profiles.value.any { it.id == 2 })

        val deletion = launch { manager.deleteProfile(2) }
        try {
            // The delete has removed profile 2's data and is about to unlist it.
            unlisting.await()
            assertTrue(realFactory.isProfileDeleted(2))
            // A sync lands now. The server still lists profile 2: its remote delete runs after the local one.
            val sync = launch { manager.replaceAllProfiles(listOf(profile(1), profile(2), profile(3))) }
            runCurrent()
            releaseUnlist.complete(Unit)
            advanceUntilIdle()
            assertTrue(deletion.isCompleted && sync.isCompleted)

            // Listed and writable, or unlisted and marked deleted; never unlisted with its writes let through.
            val listed = storedProfiles.value.any { it.id == 2 }
            val marked = realFactory.isProfileDeleted(2)
            assertTrue("profile 2 is listed=$listed and marked deleted=$marked", listed != marked)
        } finally {
            // The delete's list removal is not cancellable: a failure above must not leave it waiting.
            releaseUnlist.complete(Unit)
        }
    }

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

    private fun profileFiles(id: Int) = listOf(
        "datastore/library_preferences_p$id.preferences_pb",
        "datastore/library_preferences_p$id.preferences_pb.bak",
        "datastore/trakt_auth_store_p$id.preferences_pb.bak",
        "cw_enrichment/inprogress_$id.json",
        "cw_enrichment/nextup_$id.json",
        "cw_enrichment/nonextup_$id.json",
        "cw_enrichment/premieres_$id.json",
        "plugin_code_p$id/scraper.js"
    ).map(::file)

    private fun file(path: String) = File(tempDir, path).apply {
        parentFile?.mkdirs()
        writeText("x")
    }

    private fun profile(id: Int) = UserProfile(id = id, name = "Profile $id", avatarColorHex = "#1E88E5")
}
