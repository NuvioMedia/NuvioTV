package com.nuvio.tv.core.sync

import android.os.SystemClock
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.AuthState
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.ktor.http.Headers
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePullFreshnessTest {
    @Test
    fun `cancelling a profile pull skips token refresh and releases the next pull`() = runTest {
        val state = MutableStateFlow<AuthState>(AuthState.FullAccount("user", "test@example.org"))
        val auth = mockk<AuthManager> {
            every { authState } returns state
            every { localSession } answers { state.value.session }
        }
        val postgrest = mockk<Postgrest> { every { serializer } returns KotlinXSerializer() }
        val started = CompletableDeferred<Unit>()
        coEvery { postgrest.rpc("sync_pull_profiles") } coAnswers {
            if (started.complete(Unit)) awaitCancellation()
            PostgrestResult("[]", Headers.Empty, postgrest)
        }
        val service = ProfileSyncService(auth, postgrest, mockk(), mockk())
        val job = launch { service.pullFromRemote() }
        started.await()
        job.cancelAndJoin()
        coVerify(exactly = 0) { auth.refreshSessionIfJwtExpired(any()) }
        assertTrue(service.pullFromRemote().isSuccess)
    }

    @Test
    fun `a late profile list from another account cannot remove local profiles`() = runTest {
        val state = MutableStateFlow<AuthState>(AuthState.FullAccount("old", "old@example.org"))
        val auth = mockk<AuthManager> {
            every { authState } returns state
            every { localSession } answers { state.value.session }
        }
        val profiles = mockk<ProfileManager>(relaxUnitFun = true)
        val postgrest = mockk<Postgrest> {
            every { serializer } returns KotlinXSerializer()
        }
        coEvery { postgrest.rpc("sync_pull_profiles") } answers {
            state.value = AuthState.FullAccount("next", "next@example.org")
            PostgrestResult("""[{"profile_index":1}]""", Headers.Empty, postgrest)
        }
        val service = ProfileSyncService(auth, postgrest, profiles, mockk())
        assertTrue(service.pullFromRemote().isFailure)
        coVerify(exactly = 0) { profiles.replaceAllProfiles(any(), any()) }
    }

    @Test
    fun `a new session with the same user id refreshes profiles after local reset`() = runTest {
        val user = AuthState.FullAccount("user", "user@example.org")
        val state = MutableStateFlow<AuthState>(user)
        val auth = mockk<AuthManager> {
            every { authState } returns state
            every { localSession } answers { state.value.session }
        }
        val profiles = mockk<ProfileManager>(relaxUnitFun = true)
        val postgrest = mockk<Postgrest> { every { serializer } returns KotlinXSerializer() }
        coEvery { postgrest.rpc("sync_pull_profiles") } answers {
            PostgrestResult("""[{"profile_index":1},{"profile_index":2}]""", Headers.Empty, postgrest)
        }
        val service = ProfileSyncService(auth, postgrest, profiles, mockk())
        mockkStatic(SystemClock::class) {
            every { SystemClock.elapsedRealtime() } returns 10_000L
            service.pullFromRemote().getOrThrow()
            service.pullFromRemote().getOrThrow()
            coVerify(exactly = 1) { profiles.replaceAllProfiles(any(), any()) }
            state.value = AuthState.SignedOut
            state.value = user.copy(sessionGeneration = 1)
            service.pullFromRemote().getOrThrow()
            coVerify(exactly = 2) { profiles.replaceAllProfiles(any(), any()) }
        }
    }

    @Test
    fun recentMatchingAccountPullIsFresh() {
        val freshness = ProfilePullFreshness(userId = "user", pulledAtMs = 1_000L)

        assertTrue(freshness.isRecent("user", nowMs = 10_999L))
    }

    @Test
    fun differentExpiredOrFuturePullIsNotFresh() {
        val freshness = ProfilePullFreshness(userId = "user", pulledAtMs = 1_000L)

        assertFalse(freshness.isRecent("other", nowMs = 2_000L))
        assertFalse(freshness.isRecent("user", nowMs = 11_000L))
        assertFalse(freshness.isRecent("user", nowMs = 999L))
    }
}
