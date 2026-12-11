package com.nuvio.tv.core.profile

import android.content.Context
import com.nuvio.tv.data.local.ProfileDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class ProfileManagerActiveProfileReadyTest {

    /**
     * ProfileManager's `resolvedActiveProfileId` and `activeProfileId` each collect the persisted active
     * profile on their own. On a cold start either collector can run last. Each case holds one of the
     * two subscriptions, so both orders are covered whichever flow ProfileManager declares first.
     */
    @Test
    fun `the active profile is ready only once activeProfileId holds the persisted profile`() = runBlocking {
        for (heldSubscription in 0..1) {
            assertReadyWaitsForHeldSubscription(heldSubscription)
        }
    }

    private suspend fun assertReadyWaitsForHeldSubscription(heldSubscription: Int) {
        val persisted = 3
        val released = CompletableDeferred<Unit>()
        val delivered: MutableList<CompletableDeferred<Unit>> = Collections.synchronizedList(mutableListOf())
        val profileDataStore = mockk<ProfileDataStore>(relaxed = true) {
            every { activeProfileId } answers {
                val index = delivered.size
                val done = CompletableDeferred<Unit>().also { delivered += it }
                flow {
                    if (index == heldSubscription) released.await()
                    emit(persisted)
                    done.complete(Unit)
                }
            }
            every { profilesList } returns flowOf(emptyList())
            every { hasEverSelectedProfile } returns flowOf(true)
            every { rememberLastProfileEnabled } returns flowOf(true)
            every { confirmExitEnabled } returns flowOf(false)
            every { startupSplashEnabled } returns flowOf(true)
        }
        val manager = ProfileManager(profileDataStore, mockk(relaxed = true), emptySet(), mockk<Context>(relaxed = true))
        assertEquals("ProfileManager subscribes to the persisted active profile twice", 2, delivered.size)

        // The other subscription has delivered the persisted profile; the held one has not.
        withTimeout(5_000) {
            delivered.toList().filterIndexed { index, _ -> index != heldSubscription }.awaitAll()
        }
        val resolved = manager.resolvedActiveProfileId.value
        val active = manager.activeProfileId.value
        assertTrue(
            "exactly one of the two flows holds the persisted profile (resolved=$resolved, active=$active)",
            (resolved == persisted) != (active == persisted)
        )
        assertFalse(
            "a reader that waits for readiness would capture resolved=$resolved, active=$active",
            manager.activeProfileReady.value
        )

        released.complete(Unit)
        withTimeout(5_000) { manager.activeProfileReady.first { it } }
        assertEquals(persisted, manager.activeProfileId.value)
        assertEquals(persisted, manager.resolvedActiveProfileId.value)
    }
}
