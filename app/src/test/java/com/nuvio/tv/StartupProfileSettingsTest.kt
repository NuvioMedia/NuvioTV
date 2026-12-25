package com.nuvio.tv

import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.domain.model.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupProfileSettingsTest {
    private val account = AuthState.FullAccount("user", "test@example.org")
    private val primary = UserProfile(1, "Primary", "#000000")

    @Test
    fun `startup navigation keeps the player mounted across refresh and observes real session changes`() = runTest {
        val nextLogin = account.copy(sessionGeneration = 1)
        val other = AuthState.FullAccount("other", "other@example.org", 2)
        val states = flowOf(
            AuthState.Loading, account, AuthState.Loading, account.copy(),
            AuthState.Loading, AuthState.SignedOut, AuthState.Loading, nextLogin, other
        ).forStartupNavigation().toList()
        assertEquals(listOf(account, AuthState.SignedOut, nextLogin, other), states)
    }

    @Test
    fun `onboarding waits for confirmed auth before completing the profile pull`() = runTest {
        val auth = MutableStateFlow<AuthState>(AuthState.Loading)
        val resolved = async { auth.forStartupNavigation().first() }
        runCurrent()
        assertFalse(resolved.isCompleted)
        auth.value = account
        assertEquals(account, resolved.await())
    }

    @Test
    fun `QR login on the same primary profile replaces the empty guest snapshot before navigation`() = runTest {
        for (saved in listOf(ExperienceMode.ESSENTIAL, ExperienceMode.ADVANCED)) {
            val auth = MutableStateFlow<AuthState>(AuthState.SignedOut)
            val mode = MutableStateFlow<ExperienceMode?>(null)
            val ready = CompletableDeferred<Unit>()
            fun prefs(afterSignIn: Boolean) = mode.restoreBeforeProfileSetup(
                1, auth, flowOf(false), mode, afterSignIn
            ) { user, id ->
                assertEquals(account.session, user)
                assertEquals(1, id)
                ready.await()
                mode.value = saved
            }
            assertNull(prefs(false).first())
            auth.value = account
            val signedIn = async { prefs(true).first() }
            runCurrent()
            assertFalse(signedIn.isCompleted)
            ready.complete(Unit)
            assertEquals(saved, signedIn.await())
        }
    }

    @Test
    fun `first login waits for the remote profile picker to become visible`() = runTest {
        val profiles = MutableStateFlow(listOf(primary))
        val remote = listOf(primary, primary.copy(id = 2))
        val loaded = async { awaitSignInProfiles(profiles) { Result.success(remote) } }
        runCurrent()
        assertFalse(loaded.isCompleted)
        profiles.value = remote
        assertTrue(loaded.await())
    }

    @Test
    fun `QR login with no saved preferences can still show setup without a delay`() = runTest {
        assertTrue(awaitSignInProfiles(flowOf(listOf(primary))) { Result.success(listOf(primary)) })
        val mode = flowOf<ExperienceMode?>(null)
        var pulls = 0
        assertNull(mode.restoreBeforeProfileSetup(1, flowOf(account), flowOf(false), mode, afterSignIn = true) { _, _ ->
            pulls++
        }.first())
        assertEquals(1, pulls)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a slow failed pull still allows both retries and the picker to catch up`() = runTest {
        val remote = listOf(primary, primary.copy(id = 2))
        val profiles = MutableStateFlow(listOf(primary))
        var pulls = 0
        val loaded = async {
            awaitSignInProfiles(profiles) {
                when (++pulls) {
                    1 -> {
                        delay(4_000)
                        Result.failure(java.io.IOException("offline"))
                    }
                    2 -> awaitCancellation()
                    else -> Result.success(remote)
                }
            }
        }
        delay(8_500)
        assertEquals(3, pulls)
        assertFalse(loaded.isCompleted)
        profiles.value = remote
        assertTrue(loaded.await())
    }

    @Test
    fun `unresponsive requests and a missing profile list have bounded waits`() = runTest {
        val profiles = MutableStateFlow(listOf(primary))
        var pulls = 0
        assertFalse(awaitSignInProfiles(profiles) {
            pulls++
            awaitCancellation()
        })
        assertEquals(3, pulls)
        assertEquals(11_000L, testScheduler.currentTime)
        assertFalse(awaitSignInProfiles(profiles) { Result.success(listOf(primary, primary.copy(id = 2))) })
        assertEquals(13_000L, testScheduler.currentTime)
    }

    @Test
    fun `caller cancellation during the final profile pull cannot complete onboarding`() = runTest {
        val local = flowOf(listOf(primary))
        val lastAttempt = CompletableDeferred<Unit>()
        var pulls = 0
        var continued = false
        val job = launch {
            awaitSignInProfiles(local) {
                if (++pulls < 3) return@awaitSignInProfiles Result.failure(java.io.IOException("offline"))
                lastAttempt.complete(Unit)
                try {
                    awaitCancellation()
                } catch (error: CancellationException) {
                    Result.failure(error)
                }
            }
            continued = true
        }
        lastAttempt.await()
        job.cancelAndJoin()
        assertFalse(continued)
    }

    @Test
    fun `QR login respects local layout or mode and bounds a slow primary settings restore`() = runTest {
        val empty = flowOf<ExperienceMode?>(null)
        val saved = flowOf<ExperienceMode?>(ExperienceMode.ESSENTIAL)
        assertNull(empty.restoreBeforeProfileSetup(1, flowOf(account), flowOf(true), empty, true) { _, _ ->
            error("configured legacy layout should be used")
        }.first())
        assertEquals(ExperienceMode.ESSENTIAL, saved.restoreBeforeProfileSetup(1, flowOf(account), flowOf(false), saved, true) { _, _ ->
            error("configured experience should be used")
        }.first())
        assertNull(empty.restoreBeforeProfileSetup(1, flowOf(account), flowOf(false), empty, true) { _, _ ->
            awaitCancellation()
        }.first())
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun `first navigation snapshot uses the restored secondary mode even with a slow pull`() = runTest {
        val mode = MutableStateFlow<ExperienceMode?>(null)
        val ready = CompletableDeferred<Unit>()
        val firstMode = async {
            mode.restoreBeforeProfileSetup(2, flowOf(AuthState.Loading, account), flowOf(false), mode) { user, id ->
                assertEquals(account.session, user)
                assertEquals(2, id)
                ready.await()
                mode.value = ExperienceMode.ADVANCED
            }.first()
        }
        runCurrent()
        assertFalse(firstMode.isCompleted)
        ready.complete(Unit)
        assertEquals(ExperienceMode.ADVANCED, firstMode.await())
    }

    @Test
    fun `primary signed out and previously configured profiles do not wait for network`() = runTest {
        suspend fun checkLocal(id: Int, auth: AuthState, layout: Boolean, mode: ExperienceMode?) {
            val result = flowOf(mode).restoreBeforeProfileSetup(id, flowOf(auth), flowOf(layout), flowOf(mode)) { _, _ ->
                error("unexpected startup pull")
            }.first()
            assertEquals(mode, result)
        }
        checkLocal(1, account, false, null)
        checkLocal(2, AuthState.SignedOut, false, null)
        checkLocal(2, account, true, null)
        checkLocal(2, account, false, ExperienceMode.ESSENTIAL)
    }

    @Test
    fun `a new profile without remote preferences can choose a mode immediately`() = runTest {
        var requests = 0
        val mode = flowOf<ExperienceMode?>(null)
        assertNull(mode.restoreBeforeProfileSetup(2, flowOf(account), flowOf(false), mode) { _, _ ->
            requests++
        }.first())
        assertEquals(1, requests)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `an unresponsive server cannot block startup indefinitely`() = runTest {
        val mode = flowOf<ExperienceMode?>(null)
        assertNull(mode.restoreBeforeProfileSetup(2, flowOf(account), flowOf(false), mode) { _, _ ->
            awaitCancellation()
        }.first())
        assertEquals(5_000L, testScheduler.currentTime)
    }
}
