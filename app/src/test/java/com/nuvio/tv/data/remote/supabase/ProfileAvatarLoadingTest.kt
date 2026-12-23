package com.nuvio.tv.data.remote.supabase

import android.content.Context
import android.os.SystemClock
import com.nuvio.tv.data.local.MemberCatalogStorage
import com.nuvio.tv.domain.model.ServerConfiguration
import com.nuvio.tv.domain.model.UserProfile
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.github.jan.supabase.storage.BucketApi
import io.github.jan.supabase.storage.Storage
import io.ktor.http.Headers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileAvatarLoadingTest {
    @get:Rule val files = TemporaryFolder()
    private val postgrest = mockk<Postgrest> { every { serializer } returns KotlinXSerializer() }
    private val bucket = mockk<BucketApi>()
    private val storage = mockk<Storage>()
    private var stored: String? = null
    private val cache = mockk<MemberCatalogStorage> {
        every { loadAvatarCatalogPayload() } answers { stored }
        every { saveAvatarCatalogPayload(any()) } answers { stored = firstArg() }
    }
    private val server = mockk<ServerConfiguration> {
        every { avatarPublicBaseUrl } returns "https://example.org/avatars"
    }

    private fun repository(): AvatarRepository {
        val context = mockk<Context> { every { cacheDir } returns files.root }
        return AvatarRepository(postgrest, storage, server, cache, context)
    }

    private fun standard() = PostgrestResult(
        """[{"id":"public","display_name":"Public","category":"tv","storage_path":"public.png"}]""",
        Headers.Empty, postgrest
    )

    @Before
    fun setup() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 10_000L
        every { storage["membership-profile-avatars"] } returns bucket
        coEvery { postgrest.rpc("get_avatar_catalog") } answers { standard() }
        coEvery { postgrest.rpc("get_member_profile_avatar_catalog") } answers {
            PostgrestResult(
                """[
                  {"id":"extra","display_name":"Extra","category":"tv","storage_path":"extra.png","asset_version":1},
                  {"id":"one","display_name":"One","category":"tv","storage_path":"one.png","asset_version":1},
                  {"id":"two","display_name":"Two","category":"tv","storage_path":"two.png","asset_version":1}
                ]""", Headers.Empty, postgrest
            )
        }
        coEvery { bucket.downloadAuthenticated(any()) } returns byteArrayOf(1, 2, 3)
    }

    @After
    fun tearDown() = unmockkStatic(SystemClock::class)

    @Test
    fun `profile picker reuses the public catalog being fetched on the QR screen`() = runTest {
        val repo = repository()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coEvery { postgrest.rpc("get_avatar_catalog") } coAnswers {
            started.complete(Unit)
            resume.await()
            standard()
        }
        val warmup = async { repo.loadStandardAvatars() }
        started.await()
        val picker = async { repo.getAvatarCatalog() }
        resume.complete(Unit)
        warmup.await()
        assertEquals("https://example.org/avatars/public.png", picker.await().single().imageUrl)
        assertEquals("https://example.org/avatars/public.png", repo.getAvatarImageUrl("public", emptyList()))
        coVerify(exactly = 1) { postgrest.rpc("get_avatar_catalog") }
    }

    @Test
    fun `public and ready member images are visible while a different avatar is still downloading`() = runTest {
        val repo = repository()
        val slow = CompletableDeferred<Unit>()
        coEvery { bucket.downloadAuthenticated("two.png") } coAnswers {
            slow.complete(Unit)
            awaitCancellation()
        }
        val loading = async { repo.loadMemberAvatars(setOf("one", "two")) }
        slow.await()
        repo.loadStandardAvatars()
        val ready = repo.observeAvatarCatalog(true).first { items -> items.any { it.id == "one" } }
        assertEquals(listOf("public", "one"), ready.map { it.id })
        assertTrue(ready.last().imageUrl.startsWith("file:///"))
        assertEquals(listOf("public"), repo.observeAvatarCatalog(false).first().map { it.id })
        coVerify(exactly = 0) { bucket.downloadAuthenticated("extra.png") }
        loading.cancelAndJoin()
        repo.loadMemberAvatars(setOf("one"))
        coVerify(exactly = 1) { bucket.downloadAuthenticated("one.png") }
    }

    @Test
    fun `only assigned avatars load at login and the editor still receives the full ordered catalog`() = runTest {
        val repo = repository()
        val profile = UserProfile(1, "Primary", "#000000", avatarId = "one")
        val ids = profileAvatarIds(listOf(
            profile, profile.copy(id = 2), profile.copy(id = 3, avatarId = "extra", avatarUrl = "https://example.org/me"),
            profile.copy(id = 4, avatarId = " ")
        ))
        assertEquals(setOf("one"), ids)
        repo.loadMemberAvatars(ids)
        assertEquals(listOf("public", "one"), repo.observeAvatarCatalog(true).first().map { it.id })
        coVerify(exactly = 0) { bucket.downloadAuthenticated("extra.png") }
        assertEquals(listOf("public", "extra", "one", "two"), repo.getAvatarCatalog(true).map { it.id })
        coVerify(exactly = 1) { postgrest.rpc("get_member_profile_avatar_catalog") }
        coVerify(exactly = 1) { bucket.downloadAuthenticated("one.png") }
        val restart = repository()
        assertEquals(listOf("public", "extra", "one", "two"), restart.observeAvatarCatalog(true).first().map { it.id })
    }

    @Test
    fun `a cold picker resolves standard IDs before deciding whether to fetch member metadata`() = runTest {
        val repo = repository()
        repo.loadMemberAvatars(setOf("public"))
        coVerify(exactly = 1) { postgrest.rpc("get_avatar_catalog") }
        coVerify(exactly = 0) { postgrest.rpc("get_member_profile_avatar_catalog") }
        assertEquals("public", repo.observeAvatarCatalog(true).first().single().id)
    }

    @Test
    fun `a failed public catalog does not block assigned member avatars`() = runTest {
        val repo = repository()
        coEvery { postgrest.rpc("get_avatar_catalog") } throws java.io.IOException("unavailable")
        repo.loadMemberAvatars(setOf("one"))
        assertEquals("one", repo.observeAvatarCatalog(true).first().single().id)
        coVerify(exactly = 1) { bucket.downloadAuthenticated("one.png") }
    }

    @Test
    fun `known public profile avatars never request the member catalog`() = runTest {
        val repo = repository()
        repo.loadStandardAvatars()
        repo.loadMemberAvatars(setOf("public"))
        coVerify(exactly = 0) { postgrest.rpc("get_member_profile_avatar_catalog") }
    }

    @Test
    fun `a response started before invalidation cannot restore an obsolete catalog`() = runTest {
        val repo = repository()
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coEvery { postgrest.rpc("get_avatar_catalog") } coAnswers {
            started.complete(Unit)
            resume.await()
            standard()
        }
        val pending = async { repo.getAvatarCatalog() }
        started.await()
        repo.invalidateCache()
        resume.complete(Unit)
        assertTrue(pending.await().isEmpty())
        assertTrue(repo.observeAvatarCatalog(false).first().isEmpty())
        assertTrue(repository().observeAvatarCatalog(false).first().isEmpty())
        assertEquals("public", repo.getAvatarCatalog().single().id)
    }

    @Test
    fun `custom URLs and profiles with no avatar require no member requests`() = runTest {
        val repo = repository()
        repo.loadMemberAvatars(emptySet())
        assertNull(stored)
        coVerify(exactly = 0) { postgrest.rpc("get_member_profile_avatar_catalog") }
    }
}
